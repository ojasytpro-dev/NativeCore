mod android;
mod editor;
mod lsp;
mod process;
mod stream;
mod terminal;
mod typescript;
mod updates;
mod workspace;

use axum::{
    Json, Router,
    extract::{
        DefaultBodyLimit, Query, State, WebSocketUpgrade,
        ws::{Message, WebSocket},
    },
    http::{Request, StatusCode, header},
    middleware::{self, Next},
    response::{IntoResponse, Response},
    routing::{get, post},
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    io::{Read, Write},
    path::PathBuf,
    sync::Arc,
    time::Duration,
};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, TcpStream},
    sync::{Mutex, RwLock, broadcast},
};
use tokio_util::{sync::CancellationToken, task::TaskTracker};

type Result<T> = std::result::Result<T, String>;
fn error(error: impl std::fmt::Display) -> String {
    error.to_string()
}

struct ApiError(String);
impl From<String> for ApiError {
    fn from(value: String) -> Self {
        Self(value)
    }
}
impl IntoResponse for ApiError {
    fn into_response(self) -> Response {
        (StatusCode::BAD_REQUEST, Json(json!({"error": self.0}))).into_response()
    }
}
type Api<T> = std::result::Result<Json<T>, ApiError>;

struct Job {
    cancel: CancellationToken,
    done: CancellationToken,
}
impl Drop for Job {
    fn drop(&mut self) {
        self.cancel.cancel();
    }
}

struct Engine {
    key: String,
    workspace: RwLock<Option<PathBuf>>,
    actions: Mutex<()>,
    metro: Mutex<Option<Job>>,
    logcat: Mutex<Option<Job>>,
    task: Mutex<Option<Job>>,
    terminal: Mutex<Option<Arc<terminal::TerminalSession>>>,
    stream: Mutex<Option<Job>>,
    editor: Arc<editor::EditorEngine>,
    logs: broadcast::Sender<String>,
    shutdown: CancellationToken,
    tasks: TaskTracker,
}
type Shared = Arc<Engine>;

impl Engine {
    fn log(&self, channel: &str, level: &str, text: &str) {
        let _ = self
            .logs
            .send(json!({"channel": channel, "level": level, "text": text}).to_string());
    }
    async fn root(&self) -> Result<PathBuf> {
        self.workspace
            .read()
            .await
            .clone()
            .ok_or_else(|| "Open a workspace first.".into())
    }
    fn command(&self, command: tokio::process::Command, channel: &'static str) -> Result<Job> {
        let mut child = process::spawn_captured(command)?;
        let stdout = child.stdout().take().expect("captured stdout");
        let stderr = child.stderr().take().expect("captured stderr");
        let cancel = self.shutdown.child_token();
        let done = CancellationToken::new();
        let job = Job {
            cancel: cancel.clone(),
            done: done.clone(),
        };
        let logs = self.logs.clone();
        self.tasks.spawn(async move {
            let out = tokio::spawn(process::pipe(stdout, logs.clone(), channel, false));
            let err = tokio::spawn(process::pipe(stderr, logs.clone(), channel, true));
            let status = tokio::select! {
                _ = cancel.cancelled() => {
                    let _ = child.start_kill();
                    None
                }
                status = child.wait() => Some(status),
            };
            drop(child); // Windows job or Unix process group owns descendants.
            let _ = tokio::time::timeout(Duration::from_millis(500), async {
                let _ = tokio::join!(out, err);
            })
            .await;
            let message = match status {
                Some(Ok(status)) if status.success() => ("info", "Process finished.".into()),
                Some(Ok(status)) => ("error", format!("Process exited with {status}.")),
                Some(Err(err)) => ("error", err.to_string()),
                None => ("info", "Process stopped.".into()),
            };
            let _ = logs
                .send(json!({"channel":channel,"level":message.0,"text":message.1}).to_string());
            done.cancel();
        });
        Ok(job)
    }
}

#[tokio::main]
async fn main() -> Result<()> {
    if std::env::args_os().nth(1).is_some_and(|mode| mode == "check_for_updates") {
        return updates::run().await;
    }
    if std::env::args_os().nth(1).is_some_and(|mode| mode == "--lsp") {
        let mut args = std::env::args_os().skip(2);
        let parent = args.next().and_then(|pid| pid.to_str()?.parse::<u32>().ok());
        if let Some(node) = args.next() {
            let parent = parent.filter(|pid| *pid > 0 && *pid != std::process::id())
                .ok_or("Expected an IDE parent PID")?;
            let server = args.next().ok_or("Expected a TypeScript language server path")?;
            return typescript::run(parent, node, server.into()).await;
        }
        return lsp::run().await;
    }
    let parent = std::env::args()
        .nth(1)
        .and_then(|arg| arg.parse::<u32>().ok())
        .filter(|pid| *pid > 0 && *pid != std::process::id())
        .ok_or("Expected a parent PID")?;
    let key = std::env::var("NATIVECORE_SESSION_TOKEN").map_err(error)?;
    if key.len() != 64 || !key.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        return Err("Expected a 256-bit hexadecimal session token.".into());
    }
    let shutdown = CancellationToken::new();
    watch_parent(parent, shutdown.clone())?;
    // QProcess closes this pipe on an orderly exit; the PID handles an abrupt crash.
    let owner = shutdown.clone();
    std::thread::spawn(move || {
        let _ = std::io::stdin().read(&mut [0]);
        owner.cancel();
    });
    let app = Arc::new(Engine {
        key,
        workspace: RwLock::new(None),
        actions: Mutex::new(()),
        metro: Mutex::new(None),
        logcat: Mutex::new(None),
        task: Mutex::new(None),
        terminal: Mutex::new(None),
        stream: Mutex::new(None),
        editor: Arc::new(editor::EditorEngine::new()),
        logs: broadcast::channel(1024).0,
        shutdown: shutdown.clone(),
        tasks: TaskTracker::new(),
    });
    let router = Router::new()
        .route("/health", get(health))
        .route("/devices", get(devices))
        .route("/workspace", post(open_workspace))
        .route("/workspace/file", get(read_file).post(save_file))
        .route("/rn/routes", get(routes))
        .route("/rn/project", get(project_info))
        .route("/metro/start", post(start_metro))
        .route("/metro/status", get(metro_status))
        .route("/metro/stop", post(stop_metro))
        .route("/rn/action", post(rn_action))
        .route("/ws/logs", get(ws_logs))
        .route("/stream/start", post(start_stream))
        .route("/stream/stop", post(stop_stream))
        .route("/terminal/start", post(start_terminal))
        .route("/terminal/input", post(terminal_input))
        .route("/terminal/resize", post(resize_terminal))
        .route("/terminal/stop", post(stop_terminal))
        .route("/editor/open", post(editor_open))
        .route("/editor/delta", post(editor_delta))
        .route("/editor/completions", post(editor_completions))
        .route("/editor/quickinfo", post(editor_quickinfo))
        .route("/editor/definition", post(editor_definition))
        .route("/editor/close", post(editor_close))
        .layer(DefaultBodyLimit::max(24 * 1024 * 1024))
        .layer(middleware::from_fn_with_state(app.clone(), authenticate))
        .with_state(app.clone());

    let listener = TcpListener::bind("127.0.0.1:0").await.map_err(error)?;
    println!("{}", listener.local_addr().map_err(error)?.port());
    std::io::stdout().flush().map_err(error)?;
    tokio::spawn({
        let shutdown = shutdown.clone();
        async move {
            if tokio::signal::ctrl_c().await.is_ok() {
                shutdown.cancel();
            }
        }
    });
    axum::serve(listener, router)
        .with_graceful_shutdown(shutdown.clone().cancelled_owned())
        .await
        .map_err(error)?;
    let terminal = app.terminal.lock().await.take();
    if let Some(terminal) = terminal {
        let _ = terminal.terminate();
    }
    app.tasks.close();
    app.tasks.wait().await;
    Ok(())
}

#[cfg(windows)]
fn watch_parent(pid: u32, shutdown: CancellationToken) -> Result<()> {
    use windows::Win32::{
        Foundation::CloseHandle,
        System::Threading::{OpenProcess, PROCESS_SYNCHRONIZE, WaitForSingleObject},
    };
    let handle = unsafe { OpenProcess(PROCESS_SYNCHRONIZE, false, pid) }.map_err(error)?;
    // The pointer-sized handle belongs exclusively to the waiter until close.
    let raw = handle.0 as usize;
    std::thread::spawn(move || unsafe {
        let handle = windows::Win32::Foundation::HANDLE(raw as _);
        WaitForSingleObject(handle, u32::MAX);
        let _ = CloseHandle(handle);
        shutdown.cancel();
    });
    Ok(())
}

#[cfg(not(windows))]
fn watch_parent(_pid: u32, _shutdown: CancellationToken) -> Result<()> {
    Ok(())
}

async fn authenticate(
    State(app): State<Shared>,
    request: Request<axum::body::Body>,
    next: Next,
) -> Response {
    // Run only for the Qt client holding the one-launch token; no browser origins.
    let authorized = !request.headers().contains_key(header::ORIGIN)
        && request
            .headers()
            .get(header::AUTHORIZATION)
            .and_then(|v| v.to_str().ok())
            .and_then(|v| v.strip_prefix("Bearer "))
            .is_some_and(|value| value == app.key);
    if !authorized || app.shutdown.is_cancelled() {
        return StatusCode::UNAUTHORIZED.into_response();
    }
    next.run(request).await
}

async fn health(State(app): State<Shared>) -> Api<Value> {
    let metro = app
        .metro
        .lock()
        .await
        .as_ref()
        .is_some_and(|job| !job.done.is_cancelled() && !job.cancel.is_cancelled());
    let branch = if let Ok(root) = app.root().await {
        git_branch(&root).await
    } else {
        String::new()
    };
    Ok(Json(
        json!({"version":env!("CARGO_PKG_VERSION"),"metro":metro,"branch":branch}),
    ))
}

async fn git_branch(root: &std::path::Path) -> String {
    let mut git = process::command("git");
    git.current_dir(workspace::strip_win_prefix(&root.to_string_lossy()))
        .args(["branch", "--show-current"]);
    process::output(git)
        .await
        .ok()
        .map(|text| String::from_utf8_lossy(&text).trim().to_owned())
        .unwrap_or_default()
}

async fn devices() -> Api<Vec<android::Device>> {
    Ok(Json(android::devices().await?))
}

#[derive(Deserialize)]
struct Open {
    path: String,
}
async fn open_workspace(State(app): State<Shared>, Json(input): Json<Open>) -> Api<Value> {
    let _guard = app.actions.lock().await;
    let root = workspace::open(&input.path).await?;
    let package = workspace::package(&root).await?;
    if app.workspace.read().await.as_ref() != Some(&root) {
        if let Some(job) = app.metro.lock().await.take() {
            let _ = finish(job).await;
        }
        app.task.lock().await.take();
        if let Some(terminal) = app.terminal.lock().await.take() {
            terminal.terminate()?;
        }
        *app.workspace.write().await = Some(root.clone());
    }
    app.editor.set_workspace(root.clone()).await;
    let path = workspace::strip_win_prefix(&root.to_string_lossy());
    let branch = git_branch(&root).await;
    let scheme = workspace::expo_scheme(&root).await;
    Ok(Json(
        json!({"path":path,"branch":branch,"expo":workspace::is_expo(&package),"scheme":scheme}),
    ))
}

#[derive(Deserialize)]
struct File {
    path: String,
    #[serde(default)]
    content: String,
    #[serde(default)]
    workspace: Option<String>,
}
async fn read_file(State(app): State<Shared>, Query(input): Query<File>) -> Api<Value> {
    let root = app.root().await?;
    let content = tokio::task::spawn_blocking(move || workspace::read(&root, &input.path))
        .await
        .map_err(error)??;
    Ok(Json(json!({"content":content})))
}
async fn save_file(State(app): State<Shared>, Json(input): Json<File>) -> Api<Value> {
    let _guard = app.actions.lock().await;
    let root = app.root().await?;
    if input.workspace.as_deref().is_some_and(|requested| {
        workspace::strip_win_prefix(requested)
            != workspace::strip_win_prefix(&root.to_string_lossy())
    }) {
        return Err("The selected workspace changed before this save."
            .to_owned()
            .into());
    }
    if input.content.len() > 4 * 1024 * 1024 {
        return Err("The editor supports files up to 4 MiB.".to_owned().into());
    }
    tokio::task::spawn_blocking(move || workspace::save(&root, &input.path, &input.content))
        .await
        .map_err(error)??;
    ok()
}
async fn routes(State(app): State<Shared>) -> Api<Vec<workspace::Route>> {
    let root = app.root().await?;
    Ok(Json(
        tokio::task::spawn_blocking(move || workspace::routes(&root))
            .await
            .map_err(error)??,
    ))
}

async fn project_info(State(app): State<Shared>) -> Api<workspace::ProjectInfo> {
    let root = app.root().await?;
    Ok(Json(workspace::project_info(&root).await?))
}

fn ok() -> Api<Value> {
    Ok(Json(json!({"ok":true})))
}

#[derive(Deserialize, Default)]
struct MetroOptions {
    #[serde(default)]
    clear: bool,
    #[serde(default)]
    port: Option<u16>,
    #[serde(default)]
    web: bool,
}

async fn start_metro(State(app): State<Shared>, Json(options): Json<MetroOptions>) -> Api<Value> {
    let _guard = app.actions.lock().await;
    launch_metro(&app, options).await?;
    ok()
}

async fn metro_status(State(app): State<Shared>) -> Api<Value> {
    let root = app.root().await?;
    let running = probe_metro(8081, &root).await == Some(true);
    let expo = workspace::is_expo(&workspace::package(&root).await?);
    Ok(Json(json!({"running": running, "port": 8081, "expo": expo})))
}
async fn launch_metro(app: &Engine, options: MetroOptions) -> Result<()> {
    let root = app.root().await?;
    let package = workspace::package(&root).await?;
    let expo = workspace::is_expo(&package);
    if options.web && !expo {
        return Err("Expo Web requires an Expo workspace.".into());
    }
    let port = options.port.unwrap_or(8081);
    if port == 0 {
        return Err("Metro port must be greater than zero.".into());
    }
    let mut current = app.metro.lock().await;
    if !options.clear
        && current
            .as_ref()
            .is_some_and(|job| !job.done.is_cancelled() && !job.cancel.is_cancelled())
    {
        return Err("Metro is already running.".into());
    }
    if let Some(job) = current.take() {
        finish(job).await?;
    }
    if let Some(matches_workspace) = probe_metro(port, &root).await {
        if matches_workspace {
            if options.clear || options.web {
                return Err(format!(
                    "This project's Metro is already running on port {port}. Stop the command that started it before restarting with Web or clearing its cache."
                ));
            }
            app.log("metro", "info", &format!("Using this project's running Metro on port {port}."));
            return Ok(());
        }
        return Err(format!("Metro cannot use port {port}. Stop the process using it or select a free Metro port."));
    }
    TcpListener::bind(("0.0.0.0", port)).await.map_err(|error| {
        format!("Metro cannot use port {port}: {error}. Select a free Metro port.")
    })?;
    let mut cmd = process::command("npx");
    cmd.current_dir(workspace::strip_win_prefix(&root.to_string_lossy()))
        .args([
            "--no-install",
            if expo { "expo" } else { "react-native" },
            "start",
            "--max-workers", "2",
            "--port",
            &port.to_string(),
        ]);
    if options.web {
        cmd.arg("--web");
    }
    if options.clear {
        cmd.arg(if expo { "--clear" } else { "--reset-cache" });
    }
    *current = Some(app.command(cmd, "metro")?);
    Ok(())
}

async fn probe_metro(port: u16, root: &std::path::Path) -> Option<bool> {
    let mut stream = tokio::time::timeout(
        Duration::from_secs(1), TcpStream::connect(("127.0.0.1", port)),
    ).await.ok()?.ok()?;
    Some(metro_matches_workspace(&mut stream, root).await)
}

async fn metro_matches_workspace(stream: &mut TcpStream, root: &std::path::Path) -> bool {
    let response = tokio::time::timeout(Duration::from_secs(2), async {
        stream.write_all(b"GET /status HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n").await?;
        let mut response = Vec::new();
        stream.take(16 * 1024).read_to_end(&mut response).await?;
        Ok::<_, std::io::Error>(response)
    }).await;
    let Ok(Ok(response)) = response else { return false };
    let Ok(response) = std::str::from_utf8(&response) else { return false };
    let Some((headers, body)) = response.split_once("\r\n\r\n") else { return false };
    if !headers.lines().next().is_some_and(|status| status.split_whitespace().nth(1) == Some("200"))
        || !body.contains("packager-status:running")
    {
        return false;
    }
    let reported = headers.lines().skip(1).filter_map(|line| line.split_once(':'))
        .find(|(name, _)| name.eq_ignore_ascii_case("X-React-Native-Project-Root"));
    let Some((_, encoded)) = reported else { return false };
    let Ok(path) = percent_encoding::percent_decode_str(encoded.trim()).decode_utf8() else { return false };
    tokio::fs::canonicalize(path.as_ref()).await.is_ok_and(|reported_root| reported_root == root)
}

async fn stop_metro(State(app): State<Shared>) -> Api<Value> {
    let _guard = app.actions.lock().await;
    if let Some(job) = app.metro.lock().await.take() {
        finish(job).await?;
    }
    ok()
}

async fn finish(job: Job) -> Result<()> {
    job.cancel.cancel();
    tokio::time::timeout(Duration::from_secs(4), job.done.cancelled())
        .await
        .map_err(|_| "The previous process is still stopping.".into())
}

async fn trigger_metro_devtools(port: u16) -> bool {
    for (method, path) in [("POST", "/open-debugger"), ("GET", "/open-debugger"), ("GET", "/open-devtools")] {
        let Ok(Ok(mut stream)) = tokio::time::timeout(
            Duration::from_millis(900),
            TcpStream::connect(("127.0.0.1", port)),
        )
        .await
        else {
            return false;
        };
        let req = format!(
            "{method} {path} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        );
        if stream.write_all(req.as_bytes()).await.is_err() {
            continue;
        }
        let mut buf = [0u8; 64];
        if let Ok(Ok(n)) = tokio::time::timeout(Duration::from_millis(900), stream.read(&mut buf)).await {
            let head = String::from_utf8_lossy(&buf[..n]);
            if head.contains(" 200 ") || head.contains(" 204 ") {
                return true;
            }
        }
    }
    false
}

#[derive(Deserialize)]
struct Action {
    action: String,
    #[serde(default)]
    serial: String,
    value: Option<String>,
}

async fn reverse_metro(serial: &str) -> Result<()> {
    android::args(serial, &["reverse", "tcp:8081", "tcp:8081"]).await?;
    Ok(())
}

// Share a cold start with the Metro toolbar. Never hold the actions lock while
// waiting for the CLI: Stop and device controls must remain responsive.
async fn ensure_android_metro(app: &Engine) -> Result<PathBuf> {
    let root = app.root().await?;
    let (done, cancel) = {
        let _guard = app.actions.lock().await;
        if probe_metro(8081, &root).await == Some(true) {
            return Ok(root);
        }
        let starting = app.metro.lock().await.as_ref()
            .is_some_and(|job| !job.done.is_cancelled() && !job.cancel.is_cancelled());
        if !starting {
            app.log("metro", "info", "Starting Metro on port 8081…");
            launch_metro(app, MetroOptions::default()).await?;
        }
        let current = app.metro.lock().await;
        // A separate CLI may have become ready between the two status probes.
        let Some(job) = current.as_ref() else { return Ok(root) };
        (job.done.clone(), job.cancel.clone())
    };
    tokio::select! {
        _ = cancel.cancelled() => Err("Metro startup was cancelled.".into()),
        _ = done.cancelled() => Err("Metro exited before it was ready. Check the Metro console.".into()),
        _ = tokio::time::sleep(Duration::from_secs(90)) =>
            Err("Timed out waiting for this project's Metro on port 8081.".into()),
        _ = async {
            while probe_metro(8081, &root).await != Some(true) {
                tokio::time::sleep(Duration::from_millis(400)).await;
            }
        } => {
            app.log("metro", "info", "Metro running on port 8081.");
            Ok(root)
        }
    }
}

async fn rn_action(State(app): State<Shared>, Json(input): Json<Action>) -> Api<Value> {
    let ready_root = if matches!(input.action.as_str(), "run_android" | "reinstall_debug") {
        if !android::valid_serial(&input.serial) {
            return Err("Select an online Android device.".to_owned().into());
        }
        Some(ensure_android_metro(&app).await?)
    } else {
        None
    };
    let _guard = app.actions.lock().await;
    let serial = &input.serial;
    let bytes = match input.action.as_str() {
        "clear_cache" => {
            launch_metro(
                &app,
                MetroOptions {
                    clear: true,
                    port: None,
                    web: false,
                },
            )
            .await?;
            return ok();
        }
        "run_android" | "reinstall_debug" | "prebuild_clean" | "doctor" | "npm_script" => {
            let root = app.root().await?;
            let mut task = app.task.lock().await;
            if task.as_ref().is_some_and(|job| !job.done.is_cancelled()) {
                return Err("A project task is already running.".to_owned().into());
            }
            let package = workspace::package(&root).await?;
            let expo = workspace::is_expo(&package);
            let mut command = process::command(if input.action == "npm_script" { "npm" } else { "npx" });
            command.current_dir(workspace::strip_win_prefix(&root.to_string_lossy()));
            match input.action.as_str() {
                "run_android" | "reinstall_debug" => {
                    if ready_root.as_ref() != Some(&root) || probe_metro(8081, &root).await != Some(true) {
                        return Err("Metro stopped or the active project changed. Run again.".to_owned().into());
                    }
                    reverse_metro(serial).await?;
                    if input.action == "reinstall_debug" {
                        let id = workspace::project_info(&root).await?.android_package;
                        if id.is_empty() || input.value.as_deref() != Some(id.as_str()) {
                            return Err("Android package changed or is missing. Confirm the target again.".to_owned().into());
                        }
                        android::uninstall_debug(serial, &id).await?;
                        app.log("metro", "info", "Debug app removed. Building and installing a fresh copy…");
                    }
                    if expo {
                        command.args(["--no-install", "expo", "run:android", "--device", serial, "--no-bundler"]);
                    } else {
                        command.args(["--no-install", "react-native", "run-android", "--deviceId", serial, "--no-packager"]);
                    }
                }
                "prebuild_clean" if expo => {
                    command.args(["--no-install", "expo", "prebuild", "--clean"]);
                }
                "doctor" if expo => {
                    command.args(["--yes", "expo-doctor"]);
                }
                "doctor" => {
                    command.args(["--no-install", "react-native", "doctor"]);
                }
                "npm_script" => {
                    let name = input.value.as_deref().unwrap_or_default();
                    if name.starts_with('-') || !package["scripts"][name].is_string() {
                        return Err("Choose a script from package.json.".to_owned().into());
                    }
                    command.args(["run", name]);
                }
                _ => return Err("Expo Prebuild requires an Expo workspace.".to_owned().into()),
            };
            *task = Some(app.command(command, "metro")?);
            return ok();
        }
        "stop_project_task" => {
            if let Some(job) = app.task.lock().await.take() {
                finish(job).await?;
            }
            return ok();
        }
        "logcat" => {
            let mut cmd = android::for_device(serial)?;
            cmd.args(["logcat", "-v", "threadtime"]);
            *app.logcat.lock().await = Some(app.command(cmd, "logcat")?);
            return ok();
        }
        "logcat_stop" => {
            app.logcat.lock().await.take();
            return ok();
        }
        "deep_link" => {
            let uri = android::deep_link_uri(input.value.as_deref().unwrap_or_default())?;
            android::args(
                serial,
                &[
                    "shell",
                    "am",
                    "start",
                    "-W",
                    "-a",
                    "android.intent.action.VIEW",
                    "-d",
                    &uri,
                ],
            )
            .await?
        }
        "metro_reverse" | "preview_ready" => {
            reverse_metro(serial).await?;
            if input.action == "preview_ready" {
                let root = app.root().await?;
                if probe_metro(8081, &root).await != Some(true) {
                    return Err("Metro is not ready for this workspace.".to_owned().into());
                }
                let info = workspace::project_info(&root).await?;
                let reload = android::launch_preview(serial, &info.android_package, info.expo).await?;
                return Ok(Json(json!({"reload": reload})));
            }
            return ok();
        }
        "wheel_support" => {
            // Some touch-only emulators accept gRPC wheel events but silently discard them.
            let devices = android::args(serial, &["shell", "getevent", "-lp"]).await?;
            let wheel = String::from_utf8_lossy(&devices)
                .split_whitespace()
                .any(|cap| cap == "REL_WHEEL");
            return Ok(Json(json!({ "wheel": wheel })));
        }
        "restart_avd" => {
            if serial.strip_prefix("emulator-").and_then(|p| p.parse::<u16>().ok()).is_none() {
                return Err("Select a running Android emulator.".to_owned().into());
            }
            android::args(serial, &["reboot"]).await?
        }
        "device_settings" => android::args(
            serial,
            &["shell", "am", "start", "-a", "android.settings.SETTINGS"],
        ).await?,
        "dev_menu" => android::args(serial, &["shell", "input", "keyevent", "82"]).await?,
        "toggle_theme" => android::toggle_night(serial).await?,
        "dark" | "light" => {
            let mode = if input.action == "dark" { "yes" } else { "no" };
            android::args(serial, &["shell", "cmd", "uimode", "night", mode]).await?
        }
        "rotate" => {
            let result =
                android::args(serial, &["shell", "cmd", "window", "user-rotation"]).await?;
            let rotation = if String::from_utf8_lossy(&result).contains("lock 1") {
                "0"
            } else {
                "1"
            };
            android::args(
                serial,
                &["shell", "cmd", "window", "user-rotation", "lock", rotation],
            )
            .await?
        }
        "install_apk" => {
            let path = tokio::fs::canonicalize(input.value.unwrap_or_default())
                .await
                .map_err(error)?;
            if !path.is_file()
                || !path
                    .extension()
                    .is_some_and(|ext| ext.eq_ignore_ascii_case("apk"))
            {
                return Err("Select an APK file.".to_owned().into());
            }
            let path = workspace::strip_win_prefix(&path.to_string_lossy());
            let mut command = android::for_device(serial)?;
            command.args(["install", "-r", &path]);
            let mut task = app.task.lock().await;
            if task.as_ref().is_some_and(|job| !job.done.is_cancelled()) {
                return Err("A project task is already running.".to_owned().into());
            }
            *task = Some(app.command(command, "logcat")?);
            return ok();
        }
        "install_rn_pkg" => {
            let pkg_spec = input.value.unwrap_or_default().trim().to_owned();
            if pkg_spec.is_empty()
                || pkg_spec.len() > 128
                || pkg_spec.starts_with('-')
                || pkg_spec.contains("..")
                || !pkg_spec
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b"@._/-".contains(&b))
            {
                return Err("Invalid React Native / npm package specification.".to_owned().into());
            }
            let root = app.root().await?;
            let mut task = app.task.lock().await;
            if task.as_ref().is_some_and(|job| !job.done.is_cancelled()) {
                return Err("A project task is already running.".to_owned().into());
            }
            let package = workspace::package(&root).await?;
            let expo = workspace::is_expo(&package);
            let mut command = process::command(if expo { "npx" } else { "npm" });
            command.current_dir(workspace::strip_win_prefix(&root.to_string_lossy()));
            if expo {
                command.args(["--no-install", "expo", "install", &pkg_spec]);
            } else {
                command.args(["install", &pkg_spec]);
            }
            *task = Some(app.command(command, "metro")?);
            return ok();
        }
        "gradle_clean" => {
            let root = app.root().await?;
            let android_dir = root.join("android");
            let gradlew_file = if cfg!(windows) { android_dir.join("gradlew.bat") } else { android_dir.join("gradlew") };
            if !gradlew_file.is_file() {
                return Err("No android/gradlew wrapper found. Run Expo Prebuild or use a React Native CLI project.".to_owned().into());
            }
            let mut task = app.task.lock().await;
            if task.as_ref().is_some_and(|job| !job.done.is_cancelled()) {
                return Err("A project task is already running.".to_owned().into());
            }
            let mut command = process::command(&workspace::strip_win_prefix(&gradlew_file.to_string_lossy()));
            command.current_dir(workspace::strip_win_prefix(&android_dir.to_string_lossy()));
            command.args(["clean", "--console=plain"]);
            app.log("metro", "info", "Cleaning Android build with Gradle…");
            *task = Some(app.command(command, "metro")?);
            return ok();
        }
        "open_devtools" => {
            if trigger_metro_devtools(8081).await {
                return Ok(Json(json!({"output": "Opened React Native DevTools via Metro (port 8081)."})));
            }
            if android::valid_serial(serial) {
                android::args(serial, &["shell", "input", "keyevent", "82"]).await?
            } else {
                return Err("Start Metro or connect an Android device to open DevTools.".to_owned().into());
            }
        }
        "clear_app_data" => {
            let root = app.root().await?;
            let mut app_id = input.value.unwrap_or_default().trim().to_owned();
            if app_id.is_empty() {
                app_id = workspace::project_info(&root).await?.android_package;
            }
            if app_id.is_empty()
                || app_id.len() > 200
                || !app_id.contains('.')
                || !app_id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'_')
            {
                return Err("Specify an Android package ID (e.g. com.myapp) in app.json or build.gradle.".to_owned().into());
            }
            android::args(serial, &["shell", "pm", "clear", &app_id]).await?
        }
        _ => return Err("Unknown React Native action.".to_owned().into()),
    };
    Ok(Json(
        json!({"output":String::from_utf8_lossy(&bytes).trim()}),
    ))
}

async fn ws_logs(State(app): State<Shared>, ws: WebSocketUpgrade) -> Response {
    let logs = app.logs.subscribe();
    ws.max_message_size(4096)
        .on_upgrade(move |socket| send_logs(socket, logs, app.shutdown.clone()))
}
async fn send_logs(
    mut socket: WebSocket,
    mut logs: broadcast::Receiver<String>,
    shutdown: CancellationToken,
) {
    loop {
        let line = tokio::select! {
            _ = shutdown.cancelled() => break,
            message = socket.recv() => match message { None | Some(Err(_)) | Some(Ok(Message::Close(_))) => break, _ => continue },
            result = logs.recv() => match result {
                Ok(line) => line,
                Err(broadcast::error::RecvError::Lagged(count)) => json!({"channel":"metro","level":"warn","text":format!("Skipped {count} log messages.")}).to_string(),
                Err(_) => break,
            },
        };
        if !matches!(
            tokio::time::timeout(
                Duration::from_secs(2),
                socket.send(Message::Text(line.into()))
            )
            .await,
            Ok(Ok(()))
        ) {
            break;
        }
    }
}

#[derive(Deserialize)]
struct Serial {
    serial: String,
}
async fn start_stream(State(app): State<Shared>, Json(request): Json<Serial>) -> Api<Value> {
    let mut stream = app.stream.lock().await;
    let listener = TcpListener::bind("127.0.0.1:0").await.map_err(error)?;
    let port = listener.local_addr().map_err(error)?.port();
    let serial = request.serial;
    let _ = android::for_device(&serial)?;
    let token = app.shutdown.child_token();
    let done = CancellationToken::new();
    *stream = Some(Job {
        cancel: token.clone(),
        done: done.clone(),
    });
    let engine = app.clone();
    app.tasks.spawn(async move {
        if let Err(error) =
            stream::run(listener, &engine.key, &serial, token.clone(), &engine).await
        {
            if !token.is_cancelled() {
                engine.log("device", "error", &error);
            }
        }
        done.cancel();
    });
    Ok(Json(json!({"port":port})))
}
async fn stop_stream(State(app): State<Shared>) -> Api<Value> {
    app.stream.lock().await.take();
    ok()
}

#[derive(Deserialize)]
struct TerminalOptions {
    cols: u16,
    rows: u16,
}
async fn start_terminal(
    State(app): State<Shared>,
    Json(options): Json<TerminalOptions>,
) -> Api<Value> {
    let _guard = app.actions.lock().await;
    let mut active = app.terminal.lock().await;
    if let Some(session) = active.as_ref() {
        if session.running()? {
            return ok();
        }
    }
    active.take();
    let cwd = PathBuf::from(workspace::strip_win_prefix(
        &app.root().await?.to_string_lossy(),
    ));
    let size = terminal::dimensions(options.cols, options.rows)?;
    let (session, mut reader) =
        tokio::task::spawn_blocking(move || terminal::open_shell(cwd, size, false))
            .await
            .map_err(error)??;
    let channel = app.logs.clone();
    std::thread::spawn(move || {
        let mut chunk = [0; 8192];
        while let Ok(size) = reader.read(&mut chunk) {
            if size == 0 {
                break;
            }
            let _ = channel.send(json!({"channel":"terminal","data": &chunk[..size]}).to_string());
        }
        let _ = channel.send(json!({"channel":"terminal","ended":true}).to_string());
    });
    *active = Some(Arc::new(session));
    ok()
}
#[derive(Deserialize)]
struct Input {
    data: String,
}
async fn terminal_input(State(app): State<Shared>, Json(input): Json<Input>) -> Api<Value> {
    if input.data.len() > 8192 {
        return Err("Terminal input exceeds 8 KiB.".to_owned().into());
    }
    let session = app
        .terminal
        .lock()
        .await
        .clone()
        .ok_or_else(|| "Start the terminal first.".to_owned())?;
    tokio::task::spawn_blocking(move || {
        session
            .writer
            .lock()
            .map_err(error)?
            .write_all(input.data.as_bytes())
            .map_err(error)
    })
    .await
    .map_err(error)??;
    ok()
}
async fn stop_terminal(State(app): State<Shared>) -> Api<Value> {
    let _guard = app.actions.lock().await;
    if let Some(session) = app.terminal.lock().await.take() {
        session.terminate()?;
    }
    ok()
}

async fn resize_terminal(
    State(app): State<Shared>,
    Json(options): Json<TerminalOptions>,
) -> Api<Value> {
    let session = app
        .terminal
        .lock()
        .await
        .clone()
        .ok_or_else(|| "Start the terminal first.".to_owned())?;
    let size = terminal::dimensions(options.cols, options.rows)?;
    session
        .master
        .lock()
        .map_err(error)?
        .resize(size)
        .map_err(error)?;
    ok()
}

async fn editor_open(
    State(app): State<Shared>,
    Json(input): Json<editor::OpenDocInput>,
) -> Api<editor::AnalysisPayload> {
    Ok(Json(app.editor.open_doc(input).await?))
}

async fn editor_delta(
    State(app): State<Shared>,
    Json(input): Json<editor::DeltaInput>,
) -> Api<editor::AnalysisPayload> {
    Ok(Json(app.editor.apply_delta(input).await?))
}

async fn editor_completions(
    State(app): State<Shared>,
    Json(input): Json<editor::CursorQueryInput>,
) -> Api<editor::CompletionsResponse> {
    Ok(Json(app.editor.completions(input).await?))
}

async fn editor_quickinfo(
    State(app): State<Shared>,
    Json(input): Json<editor::CursorQueryInput>,
) -> Api<editor::QuickInfoResponse> {
    Ok(Json(app.editor.quickinfo(input).await?))
}

async fn editor_definition(
    State(app): State<Shared>,
    Json(input): Json<editor::CursorQueryInput>,
) -> Api<editor::DefinitionResponse> {
    Ok(Json(app.editor.definition(input).await?))
}

#[derive(Deserialize)]
struct CloseDocInput {
    path: String,
}

async fn editor_close(
    State(app): State<Shared>,
    Json(input): Json<CloseDocInput>,
) -> Api<Value> {
    app.editor.close_doc(&input.path).await;
    ok()
}
