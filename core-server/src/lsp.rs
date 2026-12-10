//! Standard stdio LSP transport over the existing Rope/tree-sitter/tsserver engine.
//! LSP4IJ owns editor integration, cancellation, completion UI, and marker rendering.
use crate::{Result, editor::{AnalysisPayload, CursorQueryInput, DeltaInput, EditorEngine, OpenDocInput}, workspace};
use serde_json::{Value, json};
use std::{collections::HashMap, path::{Component, Path, PathBuf}, sync::{Arc, atomic::{AtomicU64, Ordering}}, time::Duration};
use tokio::sync::{Mutex, RwLock};
use tokio_util::sync::CancellationToken;
use tower_lsp::{Client, LanguageServer, LspService, Server, jsonrpc, lsp_types::*};

const MAX_DOCUMENT_BYTES: usize = 16 * 1024 * 1024;

#[derive(Clone)]
struct Document {
    path: String,
    text: String,
    version: i32,
    revision: u64,
}

struct Backend {
    client: Client,
    engine: Arc<EditorEngine>,
    root: RwLock<Option<PathBuf>>,
    documents: Arc<RwLock<HashMap<Url, Document>>>,
    mutations: Mutex<()>,
    revision: AtomicU64,
    diagnostics: Mutex<HashMap<Url, tokio::task::JoinHandle<()>>>,
    stop: CancellationToken,
}

impl Backend {
    async fn document(&self, uri: &Url) -> jsonrpc::Result<Document> {
        self.documents.read().await.get(uri).cloned().ok_or_else(|| jsonrpc::Error::invalid_params("Document is not open"))
    }

    async fn current(&self, uri: &Url, revision: u64) -> jsonrpc::Result<()> {
        if self.documents.read().await.get(uri).is_some_and(|doc| doc.revision == revision) { Ok(()) }
        else { Err(jsonrpc::Error::new(jsonrpc::ErrorCode::ServerError(-32801))) }
    }

    async fn query_document(&self, uri: &Url) -> jsonrpc::Result<Document> {
        // Requests observe every earlier document notification after its engine update.
        let _guard = self.mutations.lock().await;
        self.document(uri).await
    }

    async fn schedule_diagnostics(&self, uri: Url) {
        let Ok(document) = self.document(&uri).await else { return; };
        let engine = self.engine.clone();
        let documents = self.documents.clone();
        let client = self.client.clone();
        let stop = self.stop.clone();
        let mut jobs = self.diagnostics.lock().await;
        if let Some(previous) = jobs.remove(&uri) { previous.abort(); }
        let key = uri.clone();
        jobs.insert(key, tokio::spawn(async move {
            tokio::select! {
                _ = stop.cancelled() => return,
                _ = tokio::time::sleep(Duration::from_millis(250)) => {}
            }
            let Ok(analysis) = engine.lsp_diagnostics(&document.path, document.revision).await else { return; };
            if documents.read().await.get(&uri).is_none_or(|current| current.revision != document.revision) { return; }
            client.publish_diagnostics(uri, diagnostics(&document.text, &analysis), Some(document.version)).await;
        }));
    }

    async fn report(&self, error: impl std::fmt::Display) {
        self.client.log_message(MessageType::ERROR, error.to_string()).await;
    }
}

#[tower_lsp::async_trait]
impl LanguageServer for Backend {
    async fn initialize(&self, params: InitializeParams) -> jsonrpc::Result<InitializeResult> {
        let uri = params.workspace_folders.as_ref().and_then(|folders| folders.first()).map(|folder| &folder.uri)
            .or(params.root_uri.as_ref()).ok_or_else(|| jsonrpc::Error::invalid_params("Open a project folder first"))?;
        let path = uri.to_file_path().map_err(|_| jsonrpc::Error::invalid_params("Workspace must use a file URI"))?;
        let root = std::fs::canonicalize(path).map_err(|error| jsonrpc::Error::invalid_params(error.to_string()))?;
        if !root.is_dir() { return Err(jsonrpc::Error::invalid_params("Workspace must be a directory")); }
        let root = PathBuf::from(workspace::strip_win_prefix(&root.to_string_lossy()));
        self.engine.set_workspace(root.clone()).await;
        *self.root.write().await = Some(root);
        Ok(InitializeResult {
            capabilities: ServerCapabilities {
                position_encoding: Some(PositionEncodingKind::UTF16),
                text_document_sync: Some(TextDocumentSyncCapability::Options(TextDocumentSyncOptions {
                    open_close: Some(true), change: Some(TextDocumentSyncKind::INCREMENTAL),
                    save: Some(TextDocumentSyncSaveOptions::SaveOptions(SaveOptions { include_text: Some(true) })),
                    ..Default::default()
                })),
                completion_provider: Some(CompletionOptions {
                    resolve_provider: Some(true), trigger_characters: Some(vec![".".into(), "<".into(), "\"".into(), "'".into(), "/".into()]),
                    ..Default::default()
                }),
                hover_provider: Some(HoverProviderCapability::Simple(true)),
                definition_provider: Some(OneOf::Left(true)),
                code_action_provider: Some(CodeActionProviderCapability::Simple(true)),
                folding_range_provider: Some(FoldingRangeProviderCapability::Simple(true)),
                ..Default::default()
            },
            server_info: Some(ServerInfo { name: "NativeCore React Native & Expo".into(), version: Some(env!("CARGO_PKG_VERSION").into()) }),
        })
    }

    async fn initialized(&self, _: InitializedParams) {
        self.client.log_message(MessageType::INFO, "NativeCore uses the project's TypeScript installation and tsconfig.json. React Native and Expo snippets are built in.").await;
        if self.root.read().await.as_ref().is_some_and(|root| !root.join("node_modules/typescript/lib/tsserver.js").is_file()) {
            self.client.show_message(MessageType::WARNING, "Install this project's dependencies to enable TypeScript types, project imports, and navigation. Built-in React Native snippets are available.").await;
        }
    }

    async fn shutdown(&self) -> jsonrpc::Result<()> {
        for (_, job) in self.diagnostics.lock().await.drain() { job.abort(); }
        self.engine.shutdown().await;
        Ok(())
    }

    async fn did_open(&self, params: DidOpenTextDocumentParams) {
        let _guard = self.mutations.lock().await;
        let item = params.text_document;
        if item.text.len() > MAX_DOCUMENT_BYTES { self.report("Document exceeds the 16 MiB language-service limit").await; return; }
        let Some(root) = self.root.read().await.clone() else { return; };
        let path = match relative_path(&root, &item.uri) { Ok(path) => path, Err(error) => { self.report(error).await; return; } };
        let revision = self.revision.fetch_add(1, Ordering::Relaxed);
        if let Err(error) = self.engine.open_doc(OpenDocInput { path: path.clone(), content: item.text.clone(), revision }).await {
            self.report(error).await; return;
        }
        self.documents.write().await.insert(item.uri.clone(), Document { path, text: item.text, version: item.version, revision });
        self.schedule_diagnostics(item.uri).await;
    }

    async fn did_change(&self, params: DidChangeTextDocumentParams) {
        let _guard = self.mutations.lock().await;
        let uri = params.text_document.uri;
        let Ok(mut document) = self.document(&uri).await else { return; };
        if params.text_document.version <= document.version { return; }
        // Validate the complete change batch before changing the engine buffer.
        let mut next_text = document.text.clone();
        let mut deltas = Vec::new();
        for change in params.content_changes {
            let (start, end) = match change.range {
                Some(range) => match (byte_offset(&next_text, range.start), byte_offset(&next_text, range.end)) {
                    (Some(start), Some(end)) if start <= end => (start, end),
                    _ => { self.report("Invalid UTF-16 document change range").await; return; }
                },
                None => (0, next_text.len()),
            };
            if next_text.len() - (end - start) + change.text.len() > MAX_DOCUMENT_BYTES { self.report("Document exceeds the language-service limit").await; return; }
            deltas.push(DeltaInput { path: document.path.clone(), revision: self.revision.fetch_add(1, Ordering::Relaxed),
                offset: next_text[..start].encode_utf16().count(), deleted_len: next_text[start..end].encode_utf16().count(), inserted_text: change.text.clone() });
            next_text.replace_range(start..end, &change.text);
        }
        for delta in deltas {
            document.revision = delta.revision;
            if let Err(error) = self.engine.apply_lsp_delta(delta).await { self.report(error).await; return; }
        }
        document.text = next_text;
        document.version = params.text_document.version;
        self.documents.write().await.insert(uri.clone(), document);
        self.schedule_diagnostics(uri).await;
    }

    async fn did_save(&self, params: DidSaveTextDocumentParams) {
        self.schedule_diagnostics(params.text_document.uri).await;
    }

    async fn did_close(&self, params: DidCloseTextDocumentParams) {
        let _guard = self.mutations.lock().await;
        let uri = params.text_document.uri;
        if let Some(job) = self.diagnostics.lock().await.remove(&uri) { job.abort(); }
        if let Some(document) = self.documents.write().await.remove(&uri) { self.engine.close_doc(&document.path).await; }
        self.client.publish_diagnostics(uri, Vec::new(), None).await;
    }

    async fn completion(&self, params: CompletionParams) -> jsonrpc::Result<Option<CompletionResponse>> {
        let uri = params.text_document_position.text_document.uri;
        let document = self.query_document(&uri).await?;
        let position = params.text_document_position.position;
        let byte = byte_offset(&document.text, position).ok_or_else(|| jsonrpc::Error::invalid_params("Invalid cursor position"))?;
        let offset = document.text[..byte].encode_utf16().count();
        let response = self.engine.lsp_completions(CursorQueryInput { path: document.path.clone(), revision: document.revision, offset }).await.map_err(jsonrpc::Error::invalid_params)?;
        self.current(&uri, document.revision).await?;
        let range = Range::new(utf16_position(&document.text, response.replace_start), position);
        let is_incomplete = response.items.len() >= 100;
        let items = response.items.into_iter().enumerate().map(|(index, item)| {
            let item_range = if let Some(span) = item.ts_span.as_ref().and_then(|span| ts_range(&document.text, span)) {
                span
            } else if item.ts_entry.is_none() && item.insert_text.starts_with('<') && response.replace_start > 0
                && document.text.encode_utf16().nth(response.replace_start - 1) == Some(u16::from(b'<')) {
                Range::new(utf16_position(&document.text, response.replace_start - 1), position)
            } else { range };
            CompletionItem {
                label: item.label,
                kind: Some(match item.kind.as_str() { "C" => CompletionItemKind::CLASS, "f" => CompletionItemKind::FUNCTION, "S" => CompletionItemKind::SNIPPET, "T" => CompletionItemKind::MODULE, _ => CompletionItemKind::PROPERTY }),
                detail: Some(item.detail),
                sort_text: Some(format!("{index:04}")),
                insert_text_format: Some(if item.is_snippet { InsertTextFormat::SNIPPET } else { InsertTextFormat::PLAIN_TEXT }),
                text_edit: Some(CompletionTextEdit::Edit(TextEdit::new(item_range, item.insert_text))),
                data: Some(json!({"uri": uri, "revision": document.revision, "symbol": item.auto_import_symbol, "module": item.auto_import_from, "entry": item.ts_entry, "offset": offset})),
                ..Default::default()
            }
        }).collect();
        Ok(Some(CompletionResponse::List(CompletionList { is_incomplete, items })))
    }

    async fn completion_resolve(&self, mut item: CompletionItem) -> jsonrpc::Result<CompletionItem> {
        let Some(data) = item.data.as_ref() else { return Ok(item); };
        let uri: Url = serde_json::from_value(data["uri"].clone()).map_err(|error| jsonrpc::Error::invalid_params(error.to_string()))?;
        let document = self.query_document(&uri).await?;
        if data["revision"].as_u64() != Some(document.revision) { return self.current(&uri, data["revision"].as_u64().unwrap_or(0)).await.map(|_| item); }
        if let (Some(entry), Some(offset)) = (data.get("entry").filter(|e| e.is_object()), data["offset"].as_u64()) {
            let detail = self.engine.lsp_completion_detail(CursorQueryInput {
                path: document.path.clone(), revision: document.revision, offset: offset as usize,
            }, entry.clone()).await;
            self.current(&uri, document.revision).await?;
            if let Some((file, detail)) = detail {
                let display = ts_display_parts(&detail["displayParts"]);
                let documentation = ts_display_parts(&detail["documentation"]);
                if !display.is_empty() { item.detail = Some(display); }
                if !documentation.is_empty() { item.documentation = Some(Documentation::String(documentation)); }
                let mut edits = Vec::new();
                if let Some(actions) = detail["codeActions"].as_array() {
                    // Resolve only edits targeting the open document, using the compiler's exact ranges.
                    for change in actions.iter().flat_map(|action| action["changes"].as_array().into_iter().flatten()) {
                        let same_file = change["fileName"].as_str().is_some_and(|name| {
                            let name = name.replace('\\', "/");
                            if cfg!(windows) { name.eq_ignore_ascii_case(&file) } else { name == file }
                        });
                        if !same_file { continue; }
                        for edit in change["textChanges"].as_array().into_iter().flatten() {
                            if let (Some(range), Some(text)) = (ts_range(&document.text, edit), edit["newText"].as_str()) {
                                edits.push(TextEdit::new(range, text.to_owned()));
                            }
                        }
                    }
                }
                if !edits.is_empty() {
                    if let Some(CompletionTextEdit::Edit(primary)) = item.text_edit.as_mut() {
                        edits.retain(|edit| {
                            if edit.range.start == edit.range.end && edit.range.start == primary.range.start {
                                primary.new_text = edit.new_text.clone() + &primary.new_text;
                                false
                            } else { edit.range.end <= primary.range.start || edit.range.start >= primary.range.end }
                        });
                    }
                    item.additional_text_edits = Some(edits);
                }
            }
            return Ok(item);
        }
        if let (Some(symbol), Some(module)) = (data["symbol"].as_str(), data["module"].as_str()) {
            if let Some(edit) = import_edit(&document.text, symbol, module) {
                if let Some(CompletionTextEdit::Edit(primary)) = item.text_edit.as_mut() {
                    if primary.range.start == edit.range.start { primary.new_text = edit.new_text + &primary.new_text; }
                    else { item.additional_text_edits = Some(vec![edit]); }
                }
            }
        }
        Ok(item)
    }

    async fn hover(&self, params: HoverParams) -> jsonrpc::Result<Option<Hover>> {
        let uri = params.text_document_position_params.text_document.uri;
        let document = self.query_document(&uri).await?;
        let byte = byte_offset(&document.text, params.text_document_position_params.position).ok_or_else(|| jsonrpc::Error::invalid_params("Invalid position"))?;
        let info = self.engine.quickinfo(CursorQueryInput { path: document.path, revision: document.revision, offset: document.text[..byte].encode_utf16().count() }).await.map_err(jsonrpc::Error::invalid_params)?;
        self.current(&uri, document.revision).await?;
        if info.display.is_empty() { return Ok(None); }
        Ok(Some(Hover { contents: HoverContents::Markup(MarkupContent { kind: MarkupKind::PlainText, value: format!("{}\n{}", info.display, info.docs) }), range: None }))
    }

    async fn goto_definition(&self, params: GotoDefinitionParams) -> jsonrpc::Result<Option<GotoDefinitionResponse>> {
        let uri = params.text_document_position_params.text_document.uri;
        let document = self.query_document(&uri).await?;
        let byte = byte_offset(&document.text, params.text_document_position_params.position).ok_or_else(|| jsonrpc::Error::invalid_params("Invalid position"))?;
        let definition = self.engine.definition(CursorQueryInput { path: document.path, revision: document.revision, offset: document.text[..byte].encode_utf16().count() }).await.map_err(jsonrpc::Error::invalid_params)?;
        self.current(&uri, document.revision).await?;
        let Some(path) = definition.rel_path else { return Ok(None); };
        let Some(root) = self.root.read().await.clone() else { return Ok(None); };
        let uri = Url::from_file_path(root.join(path)).map_err(|_| jsonrpc::Error::invalid_params("Invalid definition path"))?;
        let position = Position::new(definition.line.saturating_sub(1) as u32, 0);
        Ok(Some(GotoDefinitionResponse::Scalar(Location::new(uri, Range::new(position, position)))))
    }

    async fn folding_range(&self, params: FoldingRangeParams) -> jsonrpc::Result<Option<Vec<FoldingRange>>> {
        let uri = params.text_document.uri;
        let document = self.query_document(&uri).await?;
        let analysis = self.engine.lsp_diagnostics(&document.path, document.revision).await.map_err(jsonrpc::Error::invalid_params)?;
        self.current(&uri, document.revision).await?;
        Ok(Some(analysis.folds.into_iter().map(|fold| FoldingRange { start_line: fold.start_line.saturating_sub(1) as u32,
            end_line: fold.end_line.saturating_sub(1) as u32, start_character: None, end_character: None,
            kind: None, collapsed_text: None }).collect()))
    }

    async fn code_action(&self, params: CodeActionParams) -> jsonrpc::Result<Option<CodeActionResponse>> {
        let uri = params.text_document.uri;
        let document = self.query_document(&uri).await?;
        let analysis = self.engine.lsp_diagnostics(&document.path, document.revision).await.map_err(jsonrpc::Error::invalid_params)?;
        self.current(&uri, document.revision).await?;
        let mut actions = Vec::new();
        for diagnostic in analysis.diagnostics {
            if diagnostic.line.saturating_sub(1) < params.range.start.line as usize || diagnostic.line.saturating_sub(1) > params.range.end.line as usize { continue; }
            if let (Some(symbol), Some(module)) = (diagnostic.fix_import_symbol, diagnostic.fix_import_from) {
                if let Some(edit) = import_edit(&document.text, &symbol, &module) {
                    actions.push(CodeActionOrCommand::CodeAction(CodeAction {
                        title: diagnostic.quick_fix_label.unwrap_or_else(|| format!("Import {symbol} from {module}")),
                        kind: Some(CodeActionKind::QUICKFIX), is_preferred: Some(true),
                        edit: Some(WorkspaceEdit { changes: Some(HashMap::from([(uri.clone(), vec![edit])])), ..Default::default() }), ..Default::default()
                    }));
                }
            }
        }
        Ok(Some(actions))
    }
}

fn diagnostics(text: &str, analysis: &AnalysisPayload) -> Vec<Diagnostic> {
    analysis.diagnostics.iter().map(|diagnostic| Diagnostic {
        range: Range::new(utf16_position(text, diagnostic.start_offset), utf16_position(text, diagnostic.end_offset)),
        severity: Some(if diagnostic.is_error { DiagnosticSeverity::ERROR } else { DiagnosticSeverity::WARNING }),
        source: Some(format!("NativeCore {}", diagnostic.source)), message: diagnostic.message.clone(), ..Default::default()
    }).collect()
}

fn relative_path(root: &Path, uri: &Url) -> Result<String> {
    let path = uri.to_file_path().map_err(|_| "Expected a file URI")?;
    if path.components().any(|component| matches!(component, Component::ParentDir)) { return Err("Document path contains a parent traversal".into()); }
    let resolved = if path.exists() { std::fs::canonicalize(&path).map_err(crate::error)? }
        else { let parent = path.parent().ok_or("Document has no parent")?; std::fs::canonicalize(parent).map_err(crate::error)?.join(path.file_name().ok_or("Document has no name")?) };
    let resolved = PathBuf::from(workspace::strip_win_prefix(&resolved.to_string_lossy()));
    let root_components: Vec<_> = root.components().collect();
    let components: Vec<_> = resolved.components().collect();
    if components.len() <= root_components.len() || !root_components.iter().zip(&components).all(|(a, b)| {
        if cfg!(windows) { a.as_os_str().to_string_lossy().to_lowercase() == b.as_os_str().to_string_lossy().to_lowercase() } else { a == b }
    }) { return Err("Document is outside the workspace".into()); }
    Ok(components[root_components.len()..].iter().collect::<PathBuf>().to_string_lossy().replace('\\', "/"))
}

fn ts_display_parts(parts: &Value) -> String {
    parts.as_array().into_iter().flatten()
        .filter_map(|part| part["text"].as_str()).collect()
}

fn ts_range(text: &str, span: &Value) -> Option<Range> {
    let position = |value: &Value| {
        let line = u32::try_from(value["line"].as_u64()?).ok()?.checked_sub(1)?;
        let column = u32::try_from(value["offset"].as_u64()?).ok()?.checked_sub(1)?;
        let position = Position::new(line, column);
        byte_offset(text, position).map(|_| position)
    };
    let start = position(&span["start"])?;
    let end = position(&span["end"])?;
    (start <= end).then(|| Range::new(start, end))
}

fn byte_offset(text: &str, position: Position) -> Option<usize> {
    let mut line_start = 0;
    for _ in 0..position.line {
        line_start += text.get(line_start..)?.find('\n')? + 1;
    }
    let line_end = text[line_start..].find('\n').map_or(text.len(), |end| line_start + end);
    let line = text[line_start..line_end].trim_end_matches('\r');
    let mut units = 0;
    for (index, ch) in line.char_indices() {
        if units == position.character { return Some(line_start + index); }
        units += ch.len_utf16() as u32;
        if units > position.character { return None; }
    }
    (units == position.character).then_some(line_start + line.len())
}

fn utf16_position(text: &str, offset: usize) -> Position {
    let mut units = 0;
    let mut position = Position::new(0, 0);
    for ch in text.chars() {
        if units >= offset { break; }
        units += ch.len_utf16();
        if ch == '\n' { position.line += 1; position.character = 0; } else { position.character += ch.len_utf16() as u32; }
    }
    position
}

fn import_edit(text: &str, symbol: &str, module: &str) -> Option<TextEdit> {
    if symbol.is_empty() || module.is_empty() { return None; }
    let mut parser = tree_sitter::Parser::new();
    parser.set_language(&tree_sitter_typescript::LANGUAGE_TSX.into()).ok()?;
    let tree = parser.parse(text, None)?;
    let mut cursor = tree.root_node().walk();
    for node in tree.root_node().named_children(&mut cursor).filter(|node| node.kind() == "import_statement") {
        if has_import_binding(node, text, symbol) { return None; }
    }
    let byte = if text.starts_with("#!") { text.find('\n').map_or(text.len(), |offset| offset + 1) } else { 0 };
    let position = utf16_position(text, text[..byte].encode_utf16().count());
    let module = serde_json::to_string(module).ok()?;
    Some(TextEdit::new(Range::new(position, position), format!("import {{ {symbol} }} from {module};\n")))
}

fn has_import_binding(node: tree_sitter::Node<'_>, text: &str, symbol: &str) -> bool {
    if node.kind() == "import_specifier" {
        return node.child_by_field_name("alias").or_else(|| node.child_by_field_name("name"))
            .and_then(|binding| binding.utf8_text(text.as_bytes()).ok()).is_some_and(|binding| binding == symbol);
    }
    if node.kind() == "identifier" { return node.utf8_text(text.as_bytes()).ok() == Some(symbol); }
    let mut cursor = node.walk();
    node.named_children(&mut cursor).any(|child| has_import_binding(child, text, symbol))
}

pub async fn run() -> Result<()> {
    let engine = Arc::new(EditorEngine::new());
    let stop = CancellationToken::new();
    if let Some(parent) = std::env::args().nth(2).and_then(|value| value.parse::<u32>().ok()) {
        crate::watch_parent(parent, stop.clone())?;
    }
    let (service, socket) = LspService::new(|client| Backend { client, engine: engine.clone(), root: RwLock::new(None),
        documents: Arc::new(RwLock::new(HashMap::new())), mutations: Mutex::new(()), revision: AtomicU64::new(1),
        diagnostics: Mutex::new(HashMap::new()), stop: stop.clone() });
    tokio::select! {
        _ = Server::new(tokio::io::stdin(), tokio::io::stdout(), socket).serve(service) => {},
        _ = stop.cancelled() => {}
    }
    stop.cancel();
    engine.shutdown().await;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn utf16_positions_handle_emoji_crlf_and_end_of_file() {
        let text = "a😀b\r\nnext";
        assert_eq!(byte_offset(text, Position::new(0, 3)), Some(5));
        assert_eq!(byte_offset(text, Position::new(0, 2)), None);
        assert_eq!(byte_offset(text, Position::new(0, 4)), Some(6));
        assert_eq!(byte_offset(text, Position::new(1, 4)), Some(text.len()));
        assert_eq!(utf16_position(text, 7), Position::new(1, 1));
    }
    #[test]
    fn auto_import_preserves_shebang_and_existing_bindings() {
        assert!(import_edit("import { View } from 'react-native';", "View", "react-native").is_none());
        assert!(import_edit("import { ViewProps } from 'react-native';", "View", "react-native").is_some());
        assert_eq!(import_edit("#!/usr/bin/env node\nView", "View", "react-native").unwrap().range.start.line, 1);
        assert!(import_edit("import { View as Container } from 'react-native';", "Container", "react-native").is_none());
        assert!(import_edit("import { View as Container } from 'react-native';", "View", "react-native").is_some());
    }
}
