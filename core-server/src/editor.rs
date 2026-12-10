use crate::{Result, error, process, workspace};
use ropey::Rope;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{
    collections::{HashMap, HashSet},
    path::{Path, PathBuf},
    process::Stdio,
    sync::{
        Arc, Mutex as StdMutex,
        atomic::{AtomicBool, AtomicU64, Ordering},
    },
    time::{Duration, Instant},
};
use tokio::{
    io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader},
    process::{Child, ChildStdin},
    sync::{Mutex, oneshot},
    time::timeout,
};
use tree_sitter::{InputEdit, Node, Parser, Point, Tree};

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct EditorDiagnostic {
    pub line: usize,
    pub start_offset: usize,
    pub end_offset: usize,
    pub is_error: bool,
    pub message: String,
    pub quick_fix_label: Option<String>,
    pub fix_import_symbol: Option<String>,
    pub fix_import_from: Option<String>,
    pub source: &'static str,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct JsxNodeInfo {
    pub tag: String,
    pub attrs: String,
    pub depth: usize,
    pub line: usize,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct FoldingRange {
    pub start_line: usize,
    pub end_line: usize,
    pub kind: &'static str,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RouteRef {
    pub route: String,
    pub line: usize,
    pub start_offset: usize,
    pub end_offset: usize,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct SyntaxToken {
    pub start_offset: usize,
    pub end_offset: usize,
    pub kind: &'static str,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AnalysisPayload {
    pub revision: u64,
    pub elapsed_us: u64,
    pub diagnostics: Vec<EditorDiagnostic>,
    pub tree_nodes: Vec<JsxNodeInfo>,
    pub folds: Vec<FoldingRange>,
    pub routes: Vec<RouteRef>,
    pub tokens: Vec<SyntaxToken>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CompletionCandidate {
    pub kind: String,
    pub label: String,
    pub detail: String,
    pub source: String,
    pub insert_text: String,
    pub auto_import_symbol: Option<String>,
    pub auto_import_from: Option<String>,
    pub is_snippet: bool,
    pub score: i32,
    #[serde(skip)]
    pub ts_entry: Option<Value>,
    #[serde(skip)]
    pub ts_span: Option<Value>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct CompletionsResponse {
    pub revision: u64,
    pub replace_start: usize,
    pub prefix: String,
    pub items: Vec<CompletionCandidate>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct QuickInfoResponse {
    pub revision: u64,
    pub display: String,
    pub docs: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DefinitionResponse {
    pub revision: u64,
    pub rel_path: Option<String>,
    pub line: usize,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OpenDocInput {
    pub path: String,
    pub content: String,
    pub revision: u64,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DeltaInput {
    pub path: String,
    pub revision: u64,
    pub offset: usize,
    pub deleted_len: usize,
    pub inserted_text: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CursorQueryInput {
    pub path: String,
    pub revision: u64,
    pub offset: usize,
}

struct DocState {
    revision: u64,
    rope: Rope,
    tree: Option<Tree>,
    parser: Parser,
}

impl DocState {
    fn new(rel_path: &str, content: &str, revision: u64) -> Result<Self> {
        let mut parser = Parser::new();
        let lower = rel_path.to_ascii_lowercase();
        let lang = if lower.ends_with(".ts") && !lower.ends_with(".tsx") {
            tree_sitter_typescript::LANGUAGE_TYPESCRIPT.into()
        } else {
            tree_sitter_typescript::LANGUAGE_TSX.into()
        };
        parser.set_language(&lang).map_err(error)?;
        let rope = Rope::from_str(content);
        let tree = parse_with_rope(&mut parser, &rope, None);
        Ok(Self {
            revision,
            rope,
            tree,
            parser,
        })
    }

    fn apply_delta(
        &mut self,
        revision: u64,
        utf16_offset: usize,
        deleted_utf16: usize,
        inserted: &str,
    ) -> TsDelta {
        let total_utf16 = self.rope.len_utf16_cu();
        let u16_start = utf16_offset.min(total_utf16);
        let u16_end = (u16_start + deleted_utf16).min(total_utf16);

        let start_char = self.rope.utf16_cu_to_char(u16_start);
        let end_char = self.rope.utf16_cu_to_char(u16_end);
        let start_byte = self.rope.char_to_byte(start_char);
        let old_end_byte = self.rope.char_to_byte(end_char);
        let start_position = byte_to_point(&self.rope, start_byte);
        let old_end_position = byte_to_point(&self.rope, old_end_byte);

        // Compute 1-based tsserver (line, offset) BEFORE modifying rope
        let ts_start = char_to_ts_pos(&self.rope, start_char);
        let ts_end = char_to_ts_pos(&self.rope, end_char);

        if end_char > start_char {
            self.rope.remove(start_char..end_char);
        }
        if !inserted.is_empty() {
            self.rope.insert(start_char, inserted);
        }

        let new_end_byte = start_byte + inserted.len();
        let new_end_position = byte_to_point(&self.rope, new_end_byte);

        if let Some(tree) = self.tree.as_mut() {
            tree.edit(&InputEdit {
                start_byte,
                old_end_byte,
                new_end_byte,
                start_position,
                old_end_position,
                new_end_position,
            });
        }
        self.tree = parse_with_rope(&mut self.parser, &self.rope, self.tree.as_ref());
        self.revision = revision;

        TsDelta {
            line: ts_start.0,
            offset: ts_start.1,
            end_line: ts_end.0,
            end_offset: ts_end.1,
            insert_string: inserted.to_owned(),
        }
    }

    fn utf16_to_ts_pos(&self, utf16_offset: usize) -> (usize, usize) {
        let clamped = utf16_offset.min(self.rope.len_utf16_cu());
        let ch = self.rope.utf16_cu_to_char(clamped);
        char_to_ts_pos(&self.rope, ch)
    }

    fn text_string(&self) -> String {
        self.rope.to_string()
    }
}

struct TsDelta {
    line: usize,
    offset: usize,
    end_line: usize,
    end_offset: usize,
    insert_string: String,
}

fn parse_with_rope(parser: &mut Parser, rope: &Rope, old_tree: Option<&Tree>) -> Option<Tree> {
    parser.parse_with(
        &mut |byte_idx: usize, _pos: Point| -> &[u8] {
            if byte_idx >= rope.len_bytes() {
                return &[];
            }
            let (chunk, chunk_byte_idx, _, _) = rope.chunk_at_byte(byte_idx);
            let rel = byte_idx.saturating_sub(chunk_byte_idx);
            &chunk.as_bytes()[rel..]
        },
        old_tree,
    )
}

fn byte_to_point(rope: &Rope, byte_idx: usize) -> Point {
    let clamped = byte_idx.min(rope.len_bytes());
    let line = rope.byte_to_line(clamped);
    let line_byte = rope.line_to_byte(line);
    Point::new(line, clamped.saturating_sub(line_byte))
}

fn char_to_ts_pos(rope: &Rope, char_idx: usize) -> (usize, usize) {
    let clamped = char_idx.min(rope.len_chars());
    let line_idx = rope.char_to_line(clamped);
    let line_char = rope.line_to_char(line_idx);
    let line_u16 = rope.char_to_utf16_cu(line_char);
    let cur_u16 = rope.char_to_utf16_cu(clamped);
    (line_idx + 1, cur_u16.saturating_sub(line_u16) + 1)
}

fn byte_to_utf16(rope: &Rope, byte_idx: usize) -> usize {
    let clamped = byte_idx.min(rope.len_bytes());
    let ch = rope.byte_to_char(clamped);
    rope.char_to_utf16_cu(ch)
}

fn ts_pos_to_utf16(rope: &Rope, line_1: usize, col_1: usize) -> usize {
    let line_idx = line_1.saturating_sub(1).min(rope.len_lines().saturating_sub(1));
    let line_char = rope.line_to_char(line_idx);
    let line_u16 = rope.char_to_utf16_cu(line_char);
    (line_u16 + col_1.saturating_sub(1)).min(rope.len_utf16_cu())
}

fn normalize_rel(path: &str) -> String {
    path.replace('\\', "/").trim_start_matches("./").to_owned()
}

struct TsServerClient {
    workspace_root: PathBuf,
    stdin: Mutex<Option<ChildStdin>>,
    pending: Arc<StdMutex<HashMap<u64, oneshot::Sender<Value>>>>,
    seq: AtomicU64,
    _child: Mutex<Option<Child>>,
    opened: Mutex<HashSet<String>>,
}

impl TsServerClient {
    fn resolve_tsserver(workspace_root: &Path) -> Option<PathBuf> {
        let local = workspace_root
            .join("node_modules")
            .join("typescript")
            .join("lib")
            .join("tsserver.js");
        if local.is_file() {
            return Some(local);
        }
        if let Some(home) = std::env::var_os("NATIVECORE_HOME").map(PathBuf::from) {
            let bundled = home.join("node_modules").join("typescript").join("lib").join("tsserver.js");
            if bundled.is_file() {
                return Some(bundled);
            }
        }
        if let Ok(exe) = std::env::current_exe() {
            for ancestor in exe.ancestors().skip(1).take(5) {
                let candidate = ancestor.join("node_modules").join("typescript").join("lib").join("tsserver.js");
                if candidate.is_file() {
                    return Some(candidate);
                }
            }
        }
        None
    }

    async fn spawn(workspace_root: &Path) -> Option<Arc<Self>> {
        let tsserver_js = Self::resolve_tsserver(workspace_root)?;
        let clean_root = workspace::strip_win_prefix(&workspace_root.to_string_lossy());
        let mut cmd = process::command("node");
        cmd.current_dir(&clean_root)
            .arg(workspace::strip_win_prefix(&tsserver_js.to_string_lossy()))
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::null());
        let mut child = cmd.spawn().ok()?;
        let stdin = child.stdin.take()?;
        let stdout = child.stdout.take()?;
        let pending: Arc<StdMutex<HashMap<u64, oneshot::Sender<Value>>>> =
            Arc::new(StdMutex::new(HashMap::new()));
        let reader_pending = pending.clone();
        tokio::spawn(async move {
            let mut reader = BufReader::new(stdout);
            loop {
                let mut content_len: Option<usize> = None;
                let mut line = String::new();
                loop {
                    line.clear();
                    match reader.read_line(&mut line).await {
                        Ok(0) | Err(_) => return,
                        Ok(_) => {
                            let trimmed = line.trim();
                            if trimmed.is_empty() {
                                break;
                            }
                            if let Some(rest) = trimmed.strip_prefix("Content-Length:") {
                                content_len = rest.trim().parse::<usize>().ok();
                            }
                        }
                    }
                }
                let Some(len) = content_len else {
                    continue;
                };
                let mut buf = vec![0u8; len];
                if reader.read_exact(&mut buf).await.is_err() {
                    return;
                }
                if let Ok(msg) = serde_json::from_slice::<Value>(&buf)
                    && msg.get("type").and_then(Value::as_str) == Some("response")
                    && let Some(req_seq) = msg.get("request_seq").and_then(Value::as_u64)
                    && let Some(tx) = reader_pending.lock().ok().and_then(|mut m| m.remove(&req_seq))
                {
                    let _ = tx.send(msg);
                }
            }
        });

        let client = Arc::new(Self {
            workspace_root: PathBuf::from(&clean_root),
            stdin: Mutex::new(Some(stdin)),
            pending,
            seq: AtomicU64::new(1),
            _child: Mutex::new(Some(child)),
            opened: Mutex::new(HashSet::new()),
        });
        let _ = client
            .notify(
                "configure",
                json!({
                    "preferences": {
                        "includeCompletionsForModuleExports": true,
                        "includeCompletionsWithInsertText": true,
                        "includeCompletionsWithSnippetText": true,
                        "includeCompletionsWithClassMemberSnippets": true,
                        "includeCompletionsWithObjectLiteralMethodSnippets": true,
                        "includeAutomaticOptionalChainCompletions": true
                    }
                }),
            )
            .await;
        Some(client)
    }

    fn abs_file(&self, rel_path: &str) -> String {
        let p = self.workspace_root.join(normalize_rel(rel_path));
        p.to_string_lossy().replace('\\', "/")
    }

    async fn notify(&self, command: &str, arguments: Value) -> Result<()> {
        let seq = self.seq.fetch_add(1, Ordering::Relaxed);
        let payload = json!({
            "seq": seq,
            "type": "request",
            "command": command,
            "arguments": arguments
        });
        let mut line = serde_json::to_string(&payload).map_err(error)?;
        line.push('\n');
        let mut guard = self.stdin.lock().await;
        if let Some(stdin) = guard.as_mut() {
            stdin.write_all(line.as_bytes()).await.map_err(error)?;
            stdin.flush().await.map_err(error)?;
        }
        Ok(())
    }

    async fn request(&self, command: &str, arguments: Value, timeout_ms: u64) -> Result<Value> {
        let seq = self.seq.fetch_add(1, Ordering::Relaxed);
        let (tx, rx) = oneshot::channel();
        if let Ok(mut map) = self.pending.lock() {
            map.insert(seq, tx);
        }
        let payload = json!({
            "seq": seq,
            "type": "request",
            "command": command,
            "arguments": arguments
        });
        let mut line = serde_json::to_string(&payload).map_err(error)?;
        line.push('\n');
        {
            let mut guard = self.stdin.lock().await;
            let Some(stdin) = guard.as_mut() else {
                if let Ok(mut map) = self.pending.lock() {
                    map.remove(&seq);
                }
                return Err("tsserver stdin closed".into());
            };
            if let Err(err) = stdin.write_all(line.as_bytes()).await {
                if let Ok(mut map) = self.pending.lock() {
                    map.remove(&seq);
                }
                return Err(error(err));
            }
            let _ = stdin.flush().await;
        }
        match timeout(Duration::from_millis(timeout_ms), rx).await {
            Ok(Ok(val)) => Ok(val),
            _ => {
                if let Ok(mut map) = self.pending.lock() {
                    map.remove(&seq);
                }
                Err(format!("tsserver {command} timed out"))
            }
        }
    }

    async fn ensure_open(&self, rel_path: &str, content: &str) {
        let file = self.abs_file(rel_path);
        let mut opened = self.opened.lock().await;
        if opened.insert(file.clone()) {
            let lower = rel_path.to_ascii_lowercase();
            let kind = if lower.ends_with(".tsx") {
                "TSX"
            } else if lower.ends_with(".jsx") {
                "JSX"
            } else if lower.ends_with(".js") {
                "JS"
            } else {
                "TS"
            };
            let root = workspace::strip_win_prefix(&self.workspace_root.to_string_lossy()).replace('\\', "/");
            let _ = self
                .notify(
                    "open",
                    json!({
                        "file": file,
                        "fileContent": content,
                        "scriptKindName": kind,
                        "projectRootPath": root
                    }),
                )
                .await;
        }
    }

    async fn send_change(&self, rel_path: &str, delta: &TsDelta) {
        let file = self.abs_file(rel_path);
        let _ = self
            .notify(
                "change",
                json!({
                    "file": file,
                    "line": delta.line,
                    "offset": delta.offset,
                    "endLine": delta.end_line,
                    "endOffset": delta.end_offset,
                    "insertString": delta.insert_string
                }),
            )
            .await;
    }

    async fn close_file(&self, rel_path: &str) {
        let file = self.abs_file(rel_path);
        if self.opened.lock().await.remove(&file) {
            let _ = self.notify("close", json!({ "file": file })).await;
        }
    }
}

pub struct EditorEngine {
    docs: StdMutex<HashMap<String, DocState>>,
    ts: Mutex<Option<Arc<TsServerClient>>>,
    workspace_root: Mutex<Option<PathBuf>>,
    closing: AtomicBool,
}

impl EditorEngine {
    pub fn new() -> Self {
        Self {
            docs: StdMutex::new(HashMap::new()),
            ts: Mutex::new(None),
            workspace_root: Mutex::new(None),
            closing: AtomicBool::new(false),
        }
    }

    pub async fn set_workspace(&self, root: PathBuf) {
        self.closing.store(false, Ordering::Release);
        {
            *self.workspace_root.lock().await = Some(root.clone());
            *self.ts.lock().await = None;
        }
        if let Ok(mut docs) = self.docs.lock() {
            docs.clear();
        }
        // TypeScript starts on the first document request. Device/Metro-only projects
        // do not need a second language-service process beside the dedicated LSP.
    }

    async fn ensure_ts(&self) -> Option<Arc<TsServerClient>> {
        if self.closing.load(Ordering::Acquire) { return None; }
        let mut slot = self.ts.lock().await;
        if let Some(existing) = slot.as_ref() {
            let running = existing._child.lock().await.as_mut()
                .is_some_and(|child| matches!(child.try_wait(), Ok(None)));
            if running { return Some(existing.clone()); }
            *slot = None;
        }
        let root = self.workspace_root.lock().await.clone()?;
        let spawned = TsServerClient::spawn(&root).await;
        if self.closing.load(Ordering::Acquire) { return None; }
        *slot = spawned;
        slot.clone()
    }
    pub async fn open_doc(&self, input: OpenDocInput) -> Result<AnalysisPayload> {
        let key = normalize_rel(&input.path);
        let content_clone = input.content.clone();
        let revision = input.revision;
        let payload = tokio::task::spawn_blocking({
            let key = key.clone();
            move || -> Result<(DocState, AnalysisPayload)> {
                let start = Instant::now();
                let doc = DocState::new(&key, &content_clone, revision)?;
                let mut payload = analyze_doc(&doc, start.elapsed().as_micros() as u64);
                payload.revision = revision;
                Ok((doc, payload))
            }
        })
        .await
        .map_err(error)??;

        let (doc, analysis) = payload;
        if let Ok(mut docs) = self.docs.lock() {
            docs.insert(key.clone(), doc);
        }
        if let Some(ts) = self.ensure_ts().await {
            ts.ensure_open(&key, &input.content).await;
        }
        Ok(analysis)
    }

    pub async fn apply_delta(&self, input: DeltaInput) -> Result<AnalysisPayload> {
        self.apply_delta_inner(input, true).await
    }

    pub async fn apply_lsp_delta(&self, input: DeltaInput) -> Result<AnalysisPayload> {
        self.apply_delta_inner(input, false).await
    }

    async fn apply_delta_inner(&self, input: DeltaInput, semantic: bool) -> Result<AnalysisPayload> {
        let key = normalize_rel(&input.path);
        let revision = input.revision;
        let offset = input.offset;
        let deleted_len = input.deleted_len;
        let inserted = input.inserted_text;

        let (ts_delta, mut analysis, snapshot_for_open) = {
            let mut docs = self.docs.lock().map_err(|_| "editor lock poisoned")?;
            let Some(doc) = docs.get_mut(&key) else {
                return Err("Document not opened in Rust buffer".into());
            };
            let start = Instant::now();
            let delta = doc.apply_delta(revision, offset, deleted_len, &inserted);
            let analysis = analyze_doc(doc, start.elapsed().as_micros() as u64);
            (delta, analysis, None::<String>)
        };
        let _ = snapshot_for_open;

        if let Some(ts) = self.ts.lock().await.clone() {
            ts.send_change(&key, &ts_delta).await;
            if semantic && (inserted.len() <= 2 || analysis.diagnostics.is_empty()) {
                let file = ts.abs_file(&key);
                if let Ok(resp) = ts
                    .request("semanticDiagnosticsSync", json!({ "file": file }), 450)
                    .await
                    && let Ok(docs) = self.docs.lock()
                    && let Some(doc) = docs.get(&key)
                    && doc.revision == revision
                {
                    append_ts_diagnostics(&doc.rope, &resp, &mut analysis.diagnostics);
                }
            }
        }
        Ok(analysis)
    }

    pub async fn close_doc(&self, rel_path: &str) {
        let key = normalize_rel(rel_path);
        if let Ok(mut docs) = self.docs.lock() {
            docs.remove(&key);
        }
        if let Some(ts) = self.ts.lock().await.clone() {
            ts.close_file(&key).await;
        }
    }

    pub async fn lsp_diagnostics(&self, path: &str, revision: u64) -> Result<AnalysisPayload> {
        let key = normalize_rel(path);
        let (mut analysis, content) = {
            let docs = self.docs.lock().map_err(|_| "editor lock poisoned")?;
            let doc = docs.get(&key).ok_or("Document not open")?;
            if doc.revision != revision { return Err("Document changed".into()); }
            (analyze_doc(doc, 0), doc.text_string())
        };
        analysis.revision = revision;
        if let Some(ts) = self.ensure_ts().await {
            ts.ensure_open(&key, &content).await;
            let file = ts.abs_file(&key);
            // The initial project graph can take several seconds. This background
            // diagnostic request does not block document changes or completion UI.
            if let Ok(response) = ts.request("semanticDiagnosticsSync", json!({"file": file}), 15000).await {
                let docs = self.docs.lock().map_err(|_| "editor lock poisoned")?;
                let doc = docs.get(&key).ok_or("Document closed")?;
                if doc.revision != revision { return Err("Document changed".into()); }
                append_ts_diagnostics(&doc.rope, &response, &mut analysis.diagnostics);
            }
        }
        Ok(analysis)
    }

    pub async fn shutdown(&self) {
        self.closing.store(true, Ordering::Release);
        *self.workspace_root.lock().await = None;
        if let Some(ts) = self.ts.lock().await.take() {
            ts.stdin.lock().await.take();
            if let Some(mut child) = ts._child.lock().await.take() {
                let _ = child.kill().await;
                let _ = child.wait().await;
            }
        }
    }

    pub async fn completions(&self, input: CursorQueryInput) -> Result<CompletionsResponse> {
        self.complete(input, false).await
    }

    pub async fn lsp_completions(&self, input: CursorQueryInput) -> Result<CompletionsResponse> {
        self.complete(input, true).await
    }

    async fn complete(&self, input: CursorQueryInput, deferred: bool) -> Result<CompletionsResponse> {
        let key = normalize_rel(&input.path);
        let (ts_pos, prefix, replace_start, char_before, ts_file_content) = {
            let docs = self.docs.lock().map_err(|_| "editor lock poisoned")?;
            let doc = docs.get(&key).ok_or("Document not open")?;
            let ts_pos = doc.utf16_to_ts_pos(input.offset);
            let (prefix, replace_start, char_before) = extract_prefix(&doc.rope, input.offset);
            if prefix.chars().next().is_some_and(|c| c.is_ascii_digit()) {
                return Ok(CompletionsResponse {
                    revision: input.revision,
                    replace_start,
                    prefix,
                    items: Vec::new(),
                });
            }
            (
                ts_pos,
                prefix,
                replace_start,
                char_before,
                doc.text_string(),
            )
        };

        let member_access = matches!(char_before, Some('.' | '"' | '\''));
        let mut items = if deferred && member_access { Vec::new() } else { builtin_snippets_for_prefix(&prefix) };
        let mut seen: HashSet<String> = items.iter().map(|i| i.label.clone()).collect();
        for rn_item in builtin_rn_items(&prefix, char_before).into_iter().filter(|_| !deferred || !member_access) {
            if seen.insert(rn_item.label.clone()) {
                items.push(rn_item);
            }
        }
        let ts = self.ensure_ts().await;
        if let Some(ts) = ts {
            ts.ensure_open(&key, &ts_file_content).await;
            let file = ts.abs_file(&key);
            if let Ok(resp) = ts
                .request(
                    "completionInfo",
                    json!({
                        "file": file,
                        "line": ts_pos.0,
                        "offset": ts_pos.1,
                        "includeExternalModuleExports": true,
                        "includeInsertTextCompletions": true
                    }),
                    2500,
                )
                .await
            {
                let partial_span = resp.pointer("/body/optionalReplacementSpan");
                let entries = resp
                    .pointer("/body/entries")
                    .and_then(Value::as_array)
                    .map(Vec::as_slice)
                    .unwrap_or_default();
                let mut ranked: Vec<(i32, &Value)> = entries
                    .iter()
                    .filter_map(|e| {
                        let name = e.get("name")?.as_str()?;
                        if !prefix.is_empty()
                            && !name.to_ascii_lowercase().starts_with(&prefix.to_ascii_lowercase())
                        {
                            return None;
                        }
                        let src = e.get("source").and_then(Value::as_str).unwrap_or("");
                        let rank = rank_entry(name, src, char_before);
                        Some((rank, e))
                    })
                    .collect();
                ranked.sort_by(|a, b| b.0.cmp(&a.0));
                ranked.truncate(if deferred { 100 } else { 24 });

                for (idx, (score, e)) in ranked.into_iter().enumerate() {
                    let name = e.get("name").and_then(Value::as_str).unwrap_or("").to_owned();
                    let source = e.get("source").and_then(Value::as_str);
                    let key = if deferred {
                        format!("{name}\0{}", source.unwrap_or_default())
                    } else {
                        name.clone()
                    };
                    if name.is_empty() || !seen.insert(key) {
                        continue;
                    }
                    let ts_kind = e.get("kind").and_then(Value::as_str).unwrap_or("property");
                    let src = e.get("source").and_then(Value::as_str).unwrap_or("").to_owned();
                    let kind = map_kind(ts_kind, &name);
                    let mut auto_symbol = None;
                    let mut auto_from = None;
                    let mut detail = e
                        .get("sourceDisplay")
                        .and_then(Value::as_array)
                        .map(|arr| {
                            arr.iter()
                                .filter_map(|v| v.get("text").and_then(Value::as_str))
                                .collect::<String>()
                        })
                        .unwrap_or_default();

                    if !deferred && !src.is_empty() && idx < 6 {
                        if let Ok(det) = ts
                            .request(
                                "completionEntryDetails",
                                json!({
                                    "file": file,
                                    "line": ts_pos.0,
                                    "offset": ts_pos.1,
                                    "entryNames": [if src.is_empty() { json!(name) } else { json!({"name": name, "source": src}) }]
                                }),
                                400,
                            )
                            .await
                            && let Some(first) = det.pointer("/body/0")
                        {
                            if let Some(parts) = first.get("displayParts").and_then(Value::as_array) {
                                detail = parts
                                    .iter()
                                    .filter_map(|p| p.get("text").and_then(Value::as_str))
                                    .collect();
                            }
                            if let Some(actions) = first.get("codeActions").and_then(Value::as_array) {
                                for act in actions {
                                    let desc = act.get("description").and_then(Value::as_str).unwrap_or("");
                                    if let Some(mod_name) = desc
                                        .split('\'')
                                        .nth(1)
                                        .or_else(|| desc.split('"').nth(1))
                                    {
                                        auto_symbol = Some(name.clone());
                                        auto_from = Some(mod_name.to_owned());
                                        break;
                                    }
                                }
                            }
                        }
                        if auto_from.is_none() && (src == "react-native" || src == "expo-router" || src == "react") {
                            auto_symbol = Some(name.clone());
                            auto_from = Some(src.clone());
                        }
                    }

                    let insert_text = if deferred {
                        e.get("insertText").and_then(Value::as_str).unwrap_or(&name).to_owned()
                    } else if kind == "C" && char_before == Some('<') {
                        format!("<{name} $0></{name}>")
                    } else {
                        name.clone()
                    };
                    let ts_entry = deferred.then(|| {
                        let mut entry = json!({"name": name});
                        if let Some(source) = source { entry["source"] = json!(source); }
                        if let Some(data) = e.get("data") { entry["data"] = data.clone(); }
                        entry
                    });
                    items.push(CompletionCandidate {
                        kind,
                        label: name,
                        detail: if detail.is_empty() { src.clone() } else { detail },
                        source: if src.is_empty() { "workspace".into() } else { src },
                        insert_text,
                        auto_import_symbol: auto_symbol,
                        auto_import_from: auto_from,
                        is_snippet: deferred && e.get("isSnippet").and_then(Value::as_bool).unwrap_or(false),
                        score,
                        ts_entry,
                        ts_span: if deferred { e.get("replacementSpan").or(partial_span).cloned() } else { None },
                    });
                }
            }
        }

        items.sort_by(|a, b| b.score.cmp(&a.score));
        Ok(CompletionsResponse {
            revision: input.revision,
            replace_start: if !deferred && char_before == Some('<') && replace_start > 0 {
                replace_start - 1
            } else {
                replace_start
            },
            prefix,
            items,
        })
    }

    pub async fn lsp_completion_detail(&self, input: CursorQueryInput, entry: Value) -> Option<(String, Value)> {
        let key = normalize_rel(&input.path);
        let position = {
            let docs = self.docs.lock().ok()?;
            let doc = docs.get(&key)?;
            doc.utf16_to_ts_pos(input.offset)
        };
        let ts = self.ensure_ts().await?;
        let file = ts.abs_file(&key);
        let response = ts.request("completionEntryDetails", json!({
            "file": file,
            "line": position.0,
            "offset": position.1,
            "entryNames": [entry]
        }), 2000).await.ok()?;
        Some((file, response.pointer("/body/0")?.clone()))
    }

    pub async fn quickinfo(&self, input: CursorQueryInput) -> Result<QuickInfoResponse> {
        let key = normalize_rel(&input.path);
        let (ts_pos, ts_file_content) = {
            let docs = self.docs.lock().map_err(|_| "editor lock poisoned")?;
            let doc = docs.get(&key).ok_or("Document not open")?;
            (doc.utf16_to_ts_pos(input.offset), doc.text_string())
        };
        if let Some(ts) = self.ensure_ts().await {
            ts.ensure_open(&key, &ts_file_content).await;
            let file = ts.abs_file(&key);
            if let Ok(resp) = ts
                .request(
                    "quickinfo",
                    json!({ "file": file, "line": ts_pos.0, "offset": ts_pos.1 }),
                    500,
                )
                .await
            {
                let display = resp
                    .pointer("/body/displayString")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_owned();
                let docs = resp
                    .pointer("/body/documentation")
                    .and_then(Value::as_str)
                    .unwrap_or("")
                    .to_owned();
                return Ok(QuickInfoResponse {
                    revision: input.revision,
                    display,
                    docs,
                });
            }
        }
        Ok(QuickInfoResponse {
            revision: input.revision,
            display: String::new(),
            docs: String::new(),
        })
    }

    pub async fn definition(&self, input: CursorQueryInput) -> Result<DefinitionResponse> {
        let key = normalize_rel(&input.path);
        let (ts_pos, ts_file_content) = {
            let docs = self.docs.lock().map_err(|_| "editor lock poisoned")?;
            let doc = docs.get(&key).ok_or("Document not open")?;
            (doc.utf16_to_ts_pos(input.offset), doc.text_string())
        };
        if let Some(ts) = self.ensure_ts().await {
            ts.ensure_open(&key, &ts_file_content).await;
            let file = ts.abs_file(&key);
            if let Ok(resp) = ts
                .request(
                    "definition",
                    json!({ "file": file, "line": ts_pos.0, "offset": ts_pos.1 }),
                    600,
                )
                .await
                && let Some(first) = resp.pointer("/body/0")
                && let Some(target_file) = first.get("file").and_then(Value::as_str)
            {
                let line = first
                    .pointer("/start/line")
                    .and_then(Value::as_u64)
                    .unwrap_or(1) as usize;
                let root_norm = ts.workspace_root.to_string_lossy().replace('\\', "/");
                let target_norm = target_file.replace('\\', "/");
                let rel = target_norm
                    .strip_prefix(&root_norm)
                    .map(|s| s.trim_start_matches('/').to_owned())
                    .unwrap_or_else(|| target_norm);
                return Ok(DefinitionResponse {
                    revision: input.revision,
                    rel_path: Some(rel),
                    line,
                });
            }
        }
        Ok(DefinitionResponse {
            revision: input.revision,
            rel_path: None,
            line: 0,
        })
    }
}

fn analyze_doc(doc: &DocState, elapsed_us: u64) -> AnalysisPayload {
    let mut diagnostics = Vec::new();
    let mut tree_nodes = Vec::new();
    let mut folds = Vec::new();
    let mut routes = Vec::new();
    let mut tokens = Vec::new();

    if let Some(tree) = doc.tree.as_ref() {
        walk_ast(
            tree.root_node(),
            &doc.rope,
            0,
            &mut diagnostics,
            &mut tree_nodes,
            &mut folds,
            &mut routes,
            &mut tokens,
        );
    }

    AnalysisPayload {
        revision: doc.revision,
        elapsed_us,
        diagnostics,
        tree_nodes,
        folds,
        routes,
        tokens,
    }
}

fn slice_node(rope: &Rope, node: Node<'_>) -> String {
    let s = node.start_byte().min(rope.len_bytes());
    let e = node.end_byte().min(rope.len_bytes());
    if e <= s {
        return String::new();
    }
    rope.byte_slice(s..e).to_string()
}

fn walk_ast(
    node: Node<'_>,
    rope: &Rope,
    jsx_depth: usize,
    diagnostics: &mut Vec<EditorDiagnostic>,
    tree_nodes: &mut Vec<JsxNodeInfo>,
    folds: &mut Vec<FoldingRange>,
    routes: &mut Vec<RouteRef>,
    tokens: &mut Vec<SyntaxToken>,
) {
    let kind = node.kind();
    let start_line = node.start_position().row + 1;
    let end_line = node.end_position().row + 1;

    match kind {
        "type_identifier" => {
            if tokens.len() < 2000 {
                tokens.push(SyntaxToken {
                    start_offset: byte_to_utf16(rope, node.start_byte()),
                    end_offset: byte_to_utf16(rope, node.end_byte()),
                    kind: "TYPE",
                });
            }
        }
        "function_declaration" | "arrow_function" | "statement_block" => {
            if end_line > start_line {
                folds.push(FoldingRange {
                    start_line,
                    end_line,
                    kind: "region",
                });
            }
        }
        "jsx_element" | "jsx_self_closing_element" => {
            if end_line > start_line {
                folds.push(FoldingRange {
                    start_line,
                    end_line,
                    kind: "jsx",
                });
            }
            let open_node = if kind == "jsx_element" {
                node.child_by_field_name("open_tag").unwrap_or(node)
            } else {
                node
            };
            let tag = open_node
                .child_by_field_name("name")
                .map(|n| {
                    if tokens.len() < 2000 {
                        tokens.push(SyntaxToken {
                            start_offset: byte_to_utf16(rope, n.start_byte()),
                            end_offset: byte_to_utf16(rope, n.end_byte()),
                            kind: "JSX_TAG",
                        });
                    }
                    slice_node(rope, n)
                })
                .unwrap_or_default();

            let mut attr_names = Vec::new();
            let mut attr_summary = Vec::new();
            let mut cursor = open_node.walk();
            for child in open_node.children(&mut cursor) {
                if child.kind() == "jsx_attribute" {
                    let full_attr = slice_node(rope, child);
                    if let Some(name_node) = child.child(0) {
                        if tokens.len() < 2000 {
                            tokens.push(SyntaxToken {
                                start_offset: byte_to_utf16(rope, name_node.start_byte()),
                                end_offset: byte_to_utf16(rope, name_node.end_byte()),
                                kind: "JSX_ATTR",
                            });
                        }
                        let attr_name = slice_node(rope, name_node);
                        attr_names.push(attr_name.clone());
                        if tag == "Link" && attr_name == "href"
                            && let Some(val_node) = child.child(2)
                        {
                            let route = slice_node(rope, val_node).trim_matches(|c| c == '"' || c == '\'' || c == '{' || c == '}').to_owned();
                            if route.starts_with('/') {
                                routes.push(RouteRef {
                                    route,
                                    line: child.start_position().row + 1,
                                    start_offset: byte_to_utf16(rope, val_node.start_byte()),
                                    end_offset: byte_to_utf16(rope, val_node.end_byte()),
                                });
                            }
                        }
                    }
                    if attr_summary.len() < 2 {
                        attr_summary.push(full_attr);
                    }
                }
            }

            if !tag.is_empty() && tree_nodes.len() < 64 {
                tree_nodes.push(JsxNodeInfo {
                    tag: tag.clone(),
                    attrs: attr_summary.join(" "),
                    depth: jsx_depth,
                    line: start_line,
                });
            }

            // Semantic Check 1: FlatList missing renderItem / keyExtractor
            if tag == "FlatList" || tag.ends_with(".FlatList") {
                if !attr_names.iter().any(|a| a == "renderItem") {
                    diagnostics.push(EditorDiagnostic {
                        line: start_line,
                        start_offset: byte_to_utf16(rope, open_node.start_byte()),
                        end_offset: byte_to_utf16(rope, open_node.end_byte()),
                        is_error: false,
                        message: "<FlatList> is missing required `renderItem` prop".into(),
                        quick_fix_label: None,
                        fix_import_symbol: None,
                        fix_import_from: None,
                        source: "tree-sitter",
                    });
                }
                if !attr_names.iter().any(|a| a == "keyExtractor") {
                    diagnostics.push(EditorDiagnostic {
                        line: start_line,
                        start_offset: byte_to_utf16(rope, open_node.start_byte()),
                        end_offset: byte_to_utf16(rope, open_node.end_byte()),
                        is_error: false,
                        message: "<FlatList> should define `keyExtractor` for stable list reconciliation".into(),
                        quick_fix_label: None,
                        fix_import_symbol: None,
                        fix_import_from: None,
                        source: "tree-sitter",
                    });
                }
            }

            // Semantic Check 2: Raw jsx_text directly inside non-Text containers
            if matches!(tag.as_str(), "View" | "Pressable" | "ScrollView" | "SafeAreaView" | "TouchableOpacity") {
                let mut child_cur = node.walk();
                for ch in node.children(&mut child_cur) {
                    if ch.kind() == "jsx_text" {
                        let txt = slice_node(rope, ch);
                        if !txt.trim().is_empty() {
                            diagnostics.push(EditorDiagnostic {
                                line: ch.start_position().row + 1,
                                start_offset: byte_to_utf16(rope, ch.start_byte()),
                                end_offset: byte_to_utf16(rope, ch.end_byte()),
                                is_error: true,
                                message: format!("Text string inside <{tag}> must be wrapped in a <Text> component"),
                                quick_fix_label: Some("Import Text".into()),
                                fix_import_symbol: Some("Text".into()),
                                fix_import_from: Some("react-native".into()),
                                source: "tree-sitter",
                            });
                        }
                    }
                }
            }

            let mut next_cur = node.walk();
            for child in node.children(&mut next_cur) {
                walk_ast(child, rope, jsx_depth + 1, diagnostics, tree_nodes, folds, routes, tokens);
            }
            return;
        }
        "call_expression" => {
            if let Some(fn_node) = node.child_by_field_name("function") {
                if tokens.len() < 2000 {
                    tokens.push(SyntaxToken {
                        start_offset: byte_to_utf16(rope, fn_node.start_byte()),
                        end_offset: byte_to_utf16(rope, fn_node.end_byte()),
                        kind: "FUNCTION",
                    });
                }
                let callee = slice_node(rope, fn_node);
                if callee == "StyleSheet.create"
                    && let Some(args) = node.child_by_field_name("arguments")
                {
                    validate_stylesheet_args(args, rope, diagnostics);
                } else if (callee == "router.push" || callee == "router.replace")
                    && let Some(args) = node.child_by_field_name("arguments")
                {
                    let mut ac = args.walk();
                    for ch in args.children(&mut ac) {
                        if ch.kind() == "string" {
                            let route = slice_node(rope, ch).trim_matches(|c| c == '"' || c == '\'').to_owned();
                            routes.push(RouteRef {
                                route,
                                line: ch.start_position().row + 1,
                                start_offset: byte_to_utf16(rope, ch.start_byte()),
                                end_offset: byte_to_utf16(rope, ch.end_byte()),
                            });
                        }
                    }
                }
            }
        }
        _ => {}
    }

    let mut cur = node.walk();
    for child in node.children(&mut cur) {
        walk_ast(child, rope, jsx_depth, diagnostics, tree_nodes, folds, routes, tokens);
    }
}

fn validate_stylesheet_args(args: Node<'_>, rope: &Rope, diagnostics: &mut Vec<EditorDiagnostic>) {
    let mut cur = args.walk();
    for arg in args.children(&mut cur) {
        if arg.kind() == "object" {
            let mut style_entries = arg.walk();
            for entry in arg.children(&mut style_entries) {
                if entry.kind() == "pair"
                    && let Some(style_obj) = entry.child_by_field_name("value")
                    && style_obj.kind() == "object"
                {
                    let mut prop_cur = style_obj.walk();
                    for prop in style_obj.children(&mut prop_cur) {
                        if prop.kind() == "pair"
                            && let Some(key_node) = prop.child_by_field_name("key")
                        {
                            let key = slice_node(rope, key_node);
                            let clean = key.trim_matches(|c| c == '"' || c == '\'');
                            if !is_valid_rn_style_prop(clean) {
                                diagnostics.push(EditorDiagnostic {
                                    line: key_node.start_position().row + 1,
                                    start_offset: byte_to_utf16(rope, key_node.start_byte()),
                                    end_offset: byte_to_utf16(rope, key_node.end_byte()),
                                    is_error: false,
                                    message: format!("Unknown or web-only StyleSheet property `{clean}`"),
                                    quick_fix_label: None,
                                    fix_import_symbol: None,
                                    fix_import_from: None,
                                    source: "tree-sitter",
                                });
                            }
                        }
                    }
                }
            }
        }
    }
}

fn is_valid_rn_style_prop(name: &str) -> bool {
    matches!(
        name,
        "flex" | "flexGrow" | "flexShrink" | "flexBasis" | "flexDirection" | "flexWrap"
            | "justifyContent" | "alignItems" | "alignSelf" | "alignContent" | "gap" | "rowGap" | "columnGap"
            | "display" | "position" | "top" | "right" | "bottom" | "left" | "start" | "end" | "zIndex"
            | "width" | "height" | "minWidth" | "maxWidth" | "minHeight" | "maxHeight" | "aspectRatio"
            | "margin" | "marginTop" | "marginRight" | "marginBottom" | "marginLeft" | "marginHorizontal" | "marginVertical" | "marginStart" | "marginEnd"
            | "padding" | "paddingTop" | "paddingRight" | "paddingBottom" | "paddingLeft" | "paddingHorizontal" | "paddingVertical" | "paddingStart" | "paddingEnd"
            | "backgroundColor" | "opacity" | "overflow" | "elevation" | "direction" | "transform" | "pointerEvents"
            | "borderWidth" | "borderTopWidth" | "borderRightWidth" | "borderBottomWidth" | "borderLeftWidth"
            | "borderColor" | "borderTopColor" | "borderRightColor" | "borderBottomColor" | "borderLeftColor"
            | "borderRadius" | "borderTopLeftRadius" | "borderTopRightRadius" | "borderBottomLeftRadius" | "borderBottomRightRadius"
            | "borderStyle" | "borderCurve" | "outlineColor" | "outlineWidth" | "outlineOffset" | "outlineStyle"
            | "shadowColor" | "shadowOffset" | "shadowOpacity" | "shadowRadius" | "boxShadow"
            | "color" | "fontFamily" | "fontSize" | "fontStyle" | "fontWeight" | "fontVariant"
            | "lineHeight" | "letterSpacing" | "textAlign" | "textAlignVertical" | "textDecorationLine"
            | "textDecorationStyle" | "textDecorationColor" | "textShadowColor" | "textShadowOffset" | "textShadowRadius"
            | "textTransform" | "includeFontPadding" | "writingDirection" | "userSelect" | "verticalAlign"
            | "resizeMode" | "tintColor" | "overlayColor" | "objectFit" | "backfaceVisibility"
    )
}

fn append_ts_diagnostics(rope: &Rope, resp: &Value, out: &mut Vec<EditorDiagnostic>) {
    let Some(arr) = resp.get("body").and_then(Value::as_array) else {
        return;
    };
    for item in arr.iter().take(24) {
        let start_line = item.pointer("/start/line").and_then(Value::as_u64).unwrap_or(1) as usize;
        let start_col = item.pointer("/start/offset").and_then(Value::as_u64).unwrap_or(1) as usize;
        let end_line = item.pointer("/end/line").and_then(Value::as_u64).unwrap_or(start_line as u64) as usize;
        let end_col = item.pointer("/end/offset").and_then(Value::as_u64).unwrap_or(start_col as u64 + 1) as usize;
        let text = item.get("text").and_then(Value::as_str).unwrap_or("");
        if text.is_empty() {
            continue;
        }
        let category = item.get("category").and_then(Value::as_str).unwrap_or("error");
        let start_offset = ts_pos_to_utf16(rope, start_line, start_col);
        let end_offset = ts_pos_to_utf16(rope, end_line, end_col).max(start_offset + 1);
        out.push(EditorDiagnostic {
            line: start_line,
            start_offset,
            end_offset,
            is_error: category == "error",
            message: text.to_owned(),
            quick_fix_label: None,
            fix_import_symbol: None,
            fix_import_from: None,
            source: "tsserver",
        });
    }
}

fn extract_prefix(rope: &Rope, utf16_offset: usize) -> (String, usize, Option<char>) {
    let clamped = utf16_offset.min(rope.len_utf16_cu());
    let end_char = rope.utf16_cu_to_char(clamped);
    let mut start_char = end_char;
    while start_char > 0 {
        let ch = rope.char(start_char - 1);
        if ch.is_ascii_alphanumeric() || ch == '_' || ch == '$' {
            start_char -= 1;
        } else {
            break;
        }
    }
    let char_before = if start_char > 0 {
        Some(rope.char(start_char - 1))
    } else {
        None
    };
    let prefix = rope.slice(start_char..end_char).to_string();
    let replace_start = rope.char_to_utf16_cu(start_char);
    (prefix, replace_start, char_before)
}

fn rank_entry(name: &str, src: &str, char_before: Option<char>) -> i32 {
    let mut score = if src == "react-native" {
        800
    } else if src == "expo-router" {
        760
    } else if src == "react" {
        700
    } else if src.is_empty() {
        600
    } else {
        300
    };
    if matches!(
        name,
        "View" | "Text" | "Pressable" | "ScrollView" | "FlatList" | "Image" | "TextInput"
            | "StyleSheet" | "SafeAreaView" | "useRouter" | "useLocalSearchParams"
            | "useSegments" | "Link" | "Stack" | "Tabs" | "useState" | "useEffect"
    ) {
        score += 300;
    }
    if char_before == Some('<') && name.chars().next().is_some_and(|c| c.is_ascii_uppercase()) {
        score += 250;
    }
    score
}

fn map_kind(ts_kind: &str, name: &str) -> String {
    if name.chars().next().is_some_and(|c| c.is_ascii_uppercase())
        && !matches!(ts_kind, "interface" | "type")
    {
        return "C".into();
    }
    match ts_kind {
        "class" | "JSX attribute" => "C",
        "function" | "method" | "local function" => "f",
        "interface" | "type" | "type parameter" => "T",
        _ => "p",
    }
    .into()
}

fn builtin_snippets_for_prefix(prefix: &str) -> Vec<CompletionCandidate> {
    if prefix.is_empty() {
        return Vec::new();
    }
    let lower = prefix.to_ascii_lowercase();
    let templates = [
        (
            "rnfe",
            "React Native Functional Component + StyleSheet",
            "import React from 'react';\nimport { StyleSheet, Text, View } from 'react-native';\n\nexport default function Screen() {\n  return (\n    <View style={styles.container}>\n      <Text>$0</Text>\n    </View>\n  );\n}\n\nconst styles = StyleSheet.create({\n  container: { flex: 1, alignItems: 'center', justifyContent: 'center' },\n});\n",
        ),
        (
            "rns",
            "StyleSheet.create block",
            "const styles = StyleSheet.create({\n  container: {\n    flex: 1,$0\n  },\n});",
        ),
        (
            "useS",
            "React useState hook",
            "const [state, setState] = useState($0);",
        ),
        (
            "useE",
            "React useEffect hook",
            "useEffect(() => {\n  $0\n}, []);",
        ),
        (
            "flist",
            "React Native FlatList boilerplate",
            "<FlatList\n  data={data}\n  keyExtractor={(item) => item.id}\n  renderItem={({ item }) => (\n    <View>$0</View>\n  )}\n/>",
        ),
        (
            "exscreen",
            "Expo Router screen with Stack.Screen",
            "import { Stack } from 'expo-router';\nimport { Text, View } from 'react-native';\n\nexport default function Page() {\n  return (\n    <View style={{ flex: 1 }}>\n      <Stack.Screen options={{ title: '$0' }} />\n      <Text>Screen</Text>\n    </View>\n  );\n}\n",
        ),
    ];

    templates
        .into_iter()
        .filter(|(label, _, _)| label.to_ascii_lowercase().starts_with(&lower))
        .map(|(label, detail, insert_text)| CompletionCandidate {
            kind: "S".into(),
            label: label.into(),
            detail: detail.into(),
            source: "snippet".into(),
            insert_text: insert_text.into(),
            auto_import_symbol: None,
            auto_import_from: None,
            is_snippet: true,
            ts_entry: None,
            ts_span: None,
            score: 1200,
        })
        .collect()
}

fn builtin_rn_items(prefix: &str, char_before: Option<char>) -> Vec<CompletionCandidate> {
    let lower = prefix.to_ascii_lowercase();
    let jsx = char_before == Some('<');
    if lower.is_empty() && !jsx {
        return Vec::new();
    }
    let primitives: &[(&str, &str, &str, &str)] = &[
        ("View", "C", "react-native", "Layout container (ViewProps)"),
        ("Text", "C", "react-native", "Text primitive (TextProps)"),
        ("Pressable", "C", "react-native", "Touch handler container (PressableProps)"),
        ("ScrollView", "C", "react-native", "Scrollable view container"),
        ("FlatList", "C", "react-native", "Virtualized list component"),
        ("Image", "C", "react-native", "Image component (source, resizeMode)"),
        ("TextInput", "C", "react-native", "Editable text input field"),
        ("SafeAreaView", "C", "react-native", "Safe area inset container"),
        ("StyleSheet", "p", "react-native", "StyleSheet.create(...) API"),
        ("Link", "C", "expo-router", "Declarative navigation link"),
        ("Stack", "C", "expo-router", "Native stack navigator"),
        ("Tabs", "C", "expo-router", "Bottom tab navigator"),
        ("useRouter", "f", "expo-router", "Imperative Expo Router navigation hook"),
        ("useLocalSearchParams", "f", "expo-router", "Typed route query parameters hook"),
        ("useSegments", "f", "expo-router", "Active route segments array hook"),
        ("useState", "f", "react", "React state hook"),
        ("useEffect", "f", "react", "React side-effect hook"),
    ];
    primitives
        .iter()
        .filter(|(label, kind, _, _)| {
            if jsx && *kind != "C" {
                return false;
            }
            lower.is_empty() || label.to_ascii_lowercase().starts_with(&lower)
        })
        .map(|(label, kind, src, detail)| {
            let insert_text = if jsx && *kind == "C" {
                format!("<{label} $0></{label}>")
            } else {
                (*label).to_owned()
            };
            CompletionCandidate {
                kind: (*kind).to_owned(),
                label: (*label).to_owned(),
                detail: (*detail).to_owned(),
                source: (*src).to_owned(),
                insert_text,
                auto_import_symbol: Some((*label).to_owned()),
                auto_import_from: Some((*src).to_owned()),
                is_snippet: jsx && *kind == "C",
                ts_entry: None,
                ts_span: None,
                score: if jsx { 1100 } else { 950 },
            }
        })
        .collect()
}
