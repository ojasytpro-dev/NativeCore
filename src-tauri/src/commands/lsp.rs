use super::{fs, process};
use crate::state::{Result, SharedState, State, error};
use process_wrap::tokio::{CommandWrap, KillOnDrop};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{path::{Path, PathBuf}, process::Stdio, sync::Arc, time::Duration};
use tauri::{AppHandle, Emitter, Manager};
use tokio::{io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader}, process::{ChildStdin, ChildStdout}, sync::Mutex, time::timeout};

const MAX_MESSAGE: usize = 32 * 1024 * 1024;

pub struct TsLsp {
    id: String,
    stdin: Arc<Mutex<ChildStdin>>,
    child: process::ManagedChild,
}

impl TsLsp {
    pub async fn stop(mut self) {
        let _ = self.child.start_kill();
        let _ = timeout(Duration::from_secs(2), self.child.wait()).await;
    }
}

fn launch(root: &Path) -> Result<process::ManagedChild> {
    let executable = if cfg!(windows) { "typescript-language-server.cmd" } else { "typescript-language-server" };
    let mut candidates = vec![root.join("node_modules").join(".bin").join(executable), PathBuf::from(executable)];
    if cfg!(windows) { candidates.push(PathBuf::from("typescript-language-server.exe")); }
    let mut last_error = None;
    for candidate in candidates {
        if candidate.is_absolute() && !candidate.is_file() { continue; }
        let mut command = process::command(&candidate.to_string_lossy());
        command.current_dir(root).arg("--stdio")
            .stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::inherit());
        let mut wrapped = CommandWrap::from(command);
        wrapped.wrap(KillOnDrop);
        #[cfg(windows)]
        {
            use process_wrap::tokio::{CreationFlags, JobObject};
            use windows::Win32::System::Threading::CREATE_NO_WINDOW;
            wrapped.wrap(CreationFlags(CREATE_NO_WINDOW)).wrap(JobObject);
        }
        #[cfg(unix)]
        wrapped.wrap(process_wrap::tokio::ProcessGroup::leader());
        match wrapped.spawn() {
            Ok(child) => return Ok(child),
            Err(err) => last_error = Some(err),
        }
    }
    Err(format!("TypeScript language server could not start. Install typescript-language-server in the project or on PATH. {}", last_error.map(error).unwrap_or_default()))
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct LspMessage<'a> {
    session_id: &'a str,
    message: Value,
}

async fn read_stdout(app: &AppHandle, id: &str, stdout: ChildStdout) -> Result<()> {
    let mut stdout = BufReader::new(stdout);
    loop {
        let mut length = None;
        let mut remaining = 8192;
        loop {
            let mut header = String::new();
            let size = (&mut stdout).take(remaining).read_line(&mut header).await.map_err(error)?;
            if size == 0 { return Ok(()); }
            remaining -= size as u64;
            if remaining == 0 { return Err("Invalid TypeScript server headers.".into()); }
            if header.trim().is_empty() { break; }
            if let Some((name, value)) = header.split_once(':')
                && name.eq_ignore_ascii_case("Content-Length")
            {
                length = value.trim().parse::<usize>().ok();
            }
        }
        let length = length.filter(|length| *length > 0 && *length <= MAX_MESSAGE)
            .ok_or("Invalid TypeScript server message length.")?;
        let mut body = vec![0; length];
        stdout.read_exact(&mut body).await.map_err(error)?;
        let message = serde_json::from_slice(&body).map_err(error)?;
        app.emit("lsp:message", LspMessage { session_id: id, message }).map_err(error)?;
    }
}

#[tauri::command]
pub async fn start_ts_lsp(app: AppHandle, state: State<'_>, root_path: String, session_id: String) -> Result<()> {
    let root = fs::project_root(&state, Some(&root_path)).await?;
    let cwd = PathBuf::from(fs::strip_win_prefix(&root.to_string_lossy()));
    let mut guard = state.lock().await;
    guard.ensure_active()?;
    if guard.project.as_ref() != Some(&root) {
        return Err("The active project changed.".into());
    }
    if let Some(previous) = guard.ts_lsp.take() { previous.stop().await; }
    let mut child = launch(&cwd)?;
    let stdin = child.stdin().take().ok_or("TypeScript server stdin unavailable.")?;
    let stdout = child.stdout().take().ok_or("TypeScript server stdout unavailable.")?;
    guard.ts_lsp = Some(TsLsp { id: session_id.clone(), stdin: Arc::new(Mutex::new(stdin)), child });
    tauri::async_runtime::spawn(async move {
        let result = read_stdout(&app, &session_id, stdout).await;
        let session = {
            let shared = app.state::<SharedState>();
            let mut state = shared.lock().await;
            if state.ts_lsp.as_ref().is_some_and(|server| server.id == session_id) { state.ts_lsp.take() } else { None }
        };
        if let Some(session) = session { session.stop().await; }
        let _ = app.emit("lsp:exit", LspMessage { session_id: &session_id, message: Value::String(
            result.err().unwrap_or_else(|| "The TypeScript language server exited.".into())
        ) });
    });
    Ok(())
}

#[tauri::command]
pub async fn send_lsp_message(state: State<'_>, session_id: String, message: Value) -> Result<()> {
    let stdin = state.lock().await.ts_lsp.as_ref().filter(|server| server.id == session_id)
        .map(|server| server.stdin.clone()).ok_or("The TypeScript language server is unavailable.")?;
    let body = serde_json::to_vec(&message).map_err(error)?;
    if body.len() > MAX_MESSAGE { return Err("TypeScript server message is too large.".into()); }
    let mut stdin = stdin.lock().await;
    timeout(Duration::from_secs(5), async {
        stdin.write_all(format!("Content-Length: {}\r\n\r\n", body.len()).as_bytes()).await?;
        stdin.write_all(&body).await?;
        stdin.flush().await
    }).await.map_err(|_| "TypeScript server write timed out.")?.map_err(error)
}

#[tauri::command]
pub async fn stop_ts_lsp(state: State<'_>, session_id: String) -> Result<()> {
    let mut guard = state.lock().await;
    if guard.ts_lsp.as_ref().is_some_and(|server| server.id == session_id)
        && let Some(server) = guard.ts_lsp.take()
    {
        server.stop().await;
    }
    Ok(())
}

#[tauri::command]
pub async fn read_lsp_document(state: State<'_>, root_path: String, path: String) -> Result<String> {
    let root = fs::project_root(&state, Some(&root_path)).await?;
    let relative = Path::new(&path);
    if !relative.components().all(|part| matches!(part, std::path::Component::Normal(name)
        if name != ".git" && !name.to_string_lossy().contains(':')))
        || !matches!(relative.extension().and_then(|name| name.to_str()).map(str::to_ascii_lowercase).as_deref(),
            Some("ts" | "tsx" | "js" | "jsx" | "mts" | "cts" | "mjs" | "cjs" | "json"))
    {
        return Err("Expected a source file inside the active project.".into());
    }
    let source = tokio::fs::canonicalize(root.join(relative)).await.map_err(error)?;
    let metadata = tokio::fs::metadata(&source).await.map_err(error)?;
    if !source.starts_with(root) || !metadata.is_file() || metadata.len() > MAX_MESSAGE as u64 {
        return Err("Definition is outside the active project or exceeds the editor size limit.".into());
    }
    tokio::fs::read_to_string(source).await.map_err(error)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InlineCompletionRequest {
    endpoint: String,
    model: String,
    api_key: String,
    prefix: String,
    suffix: String,
}

#[tauri::command]
pub async fn request_inline_completion(request: InlineCompletionRequest) -> Result<String> {
    if request.prefix.len() > 32_000 || request.suffix.len() > 8_000 {
        return Err("Inline completion context is too large.".into());
    }
    let mut url = reqwest::Url::parse(&request.endpoint).map_err(error)?;
    let loopback = matches!(url.host_str(), Some("localhost" | "127.0.0.1" | "[::1]"));
    if (url.scheme() != "https" && !(url.scheme() == "http" && loopback))
        || !url.username().is_empty() || url.password().is_some()
    {
        return Err("Use a loopback HTTP or HTTPS Ollama endpoint.".into());
    }
    if !url.path().ends_with("/api/generate") {
        url.set_path(&format!("{}/api/generate", url.path().trim_end_matches('/')));
    }
    let client = reqwest::Client::builder().timeout(Duration::from_secs(15))
        .redirect(reqwest::redirect::Policy::none()).build().map_err(error)?;
    let mut call = client.post(url).json(&serde_json::json!({
        "model": request.model, "prompt": request.prefix, "suffix": request.suffix,
        "stream": false, "raw": true, "options": { "num_predict": 128, "temperature": 0.15 }
    }));
    if !request.api_key.is_empty() { call = call.bearer_auth(request.api_key); }
    let mut response = call.send().await.map_err(|_| "Inline completion endpoint is unavailable.")?
        .error_for_status().map_err(|_| "Inline completion endpoint rejected the request.")?;
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(error)? {
        if body.len() + chunk.len() > 64 * 1024 { return Err("Inline completion response is too large.".into()); }
        body.extend_from_slice(&chunk);
    }
    let result: Value = serde_json::from_slice(&body).map_err(error)?;
    Ok(result.get("response").and_then(Value::as_str).unwrap_or_default().to_owned())
}
