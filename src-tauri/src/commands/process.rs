use super::{emulator, fs};
use crate::state::{AppState, Result, State, error};
use process_wrap::tokio::{ChildWrapper, CommandWrap, KillOnDrop};
use serde::Serialize;
use std::{
    process::Stdio,
    sync::atomic::{AtomicU64, Ordering},
    time::Duration,
};
use tauri::{AppHandle, Emitter, Manager};
use tokio::{io::{AsyncBufReadExt, AsyncRead, BufReader}, process::Command, time::{sleep, timeout}};

pub type ManagedChild = Box<dyn ChildWrapper>;
static LOG_ID: AtomicU64 = AtomicU64::new(0);
const METRO_PORT: u16 = 8081;

pub fn command(tool: &str) -> Command {
    let executable = match tool {
        #[cfg(windows)]
        "npx" => "npx.cmd",
        #[cfg(windows)]
        "npm" => "npm.cmd",
        #[cfg(windows)]
        "pnpm" if windows_shim_exists("pnpm.cmd") => "pnpm.cmd",
        #[cfg(windows)]
        "bun" if windows_shim_exists("bun.cmd") => "bun.cmd",
        _ => tool,
    };
    let mut command = Command::new(executable);
    command.kill_on_drop(true).stdin(Stdio::null());
    #[cfg(windows)]
    command.creation_flags(0x08000000); // CREATE_NO_WINDOW
    command
}

#[cfg(windows)]
fn windows_shim_exists(name: &str) -> bool {
    std::env::var_os("PATH")
        .is_some_and(|path| std::env::split_paths(&path).any(|dir| dir.join(name).is_file()))
}

pub async fn output(mut command: Command) -> Result<Vec<u8>> {
    let tool = command.as_std().get_program().to_string_lossy().into_owned();
    let output = timeout(Duration::from_secs(12), command.output()).await
        .map_err(|_| format!("{tool} timed out."))?
        .map_err(|err| format!("Could not run {tool}: {err}"))?;
    if !output.status.success() {
        let detail = String::from_utf8_lossy(&output.stderr);
        return Err(format!("{tool} exited with {}. {}", output.status, detail.trim()));
    }
    Ok(output.stdout)
}

#[derive(Clone, Copy)]
pub enum LogKind {
    Metro,
    Logcat,
    Emulator,
}

pub fn metro_message(app: &AppHandle, kind: &str, text: &str) {
    let _ = app.emit("metro-log", serde_json::json!({
        "id": format!("native-{}", LOG_ID.fetch_add(1, Ordering::Relaxed)),
        "type": kind,
        "text": text,
    }));
}

pub fn logcat_message(app: &AppHandle, level: &str, tag: &str, message: &str) {
    let elapsed = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default();
    let total_secs = elapsed.as_secs() % 86_400;
    let hours = total_secs / 3_600;
    let minutes = (total_secs % 3_600) / 60;
    let seconds = total_secs % 60;
    let millis = elapsed.subsec_millis();
    let timestamp = format!("{hours:02}:{minutes:02}:{seconds:02}.{millis:03}");
    let _ = app.emit("logcat-line", serde_json::json!({
        "id": format!("native-{}", LOG_ID.fetch_add(1, Ordering::Relaxed)),
        "timestamp": timestamp,
        "level": level,
        "tag": tag,
        "message": message,
    }));
}

fn log_line(app: &AppHandle, kind: LogKind, stderr: bool, line: &str) {
    if matches!(kind, LogKind::Logcat) {
        // "threadtime": date time pid tid priority tag: message
        let mut remainder = line;
        let mut next = || {
            let (field, rest) = remainder.trim_start().split_once(char::is_whitespace).unwrap_or((remainder, ""));
            remainder = rest;
            field
        };
        let _date = next();
        let timestamp = next();
        let _pid = next();
        let _tid = next();
        let priority = next();
        let (tag, message) = remainder.trim_start()
            .split_once(':').unwrap_or(("adb", line));
        let level = match priority {
            "E" | "F" | "A" => "error",
            "W" => "warn",
            _ if stderr => "error",
            _ if tag.trim().eq_ignore_ascii_case("ReactNativeJS") => "js",
            _ => "info",
        };
        let _ = app.emit("logcat-line", serde_json::json!({
            "id": format!("native-{}", LOG_ID.fetch_add(1, Ordering::Relaxed)),
            "timestamp": timestamp, "level": level, "tag": tag.trim(), "message": message.trim_start(),
        }));
        return;
    }
    let lower = line.to_ascii_lowercase();
    let level = if lower.contains("error") || lower.contains("failed") {
        "error"
    } else if lower.contains("warn") || stderr {
        "warn"
    } else if lower.contains("bundl") && !matches!(kind, LogKind::Emulator) {
        "bundle"
    } else {
        "info"
    };
    metro_message(app, level, line);
}

pub fn pipe_observed(
    app: AppHandle, stream: impl AsyncRead + Unpin + Send + 'static, kind: LogKind, stderr: bool,
    mut observe: impl FnMut(&str) + Send + 'static,
) -> tokio::task::JoinHandle<()> {
    tokio::spawn(async move {
        let mut reader = BufReader::new(stream);
        let mut line = Vec::new();
        while let Ok(count) = reader.read_until(b'\n', &mut line).await {
            if count == 0 {
                break;
            }
            let decoded = String::from_utf8_lossy(&line);
            observe(decoded.trim_end());
            log_line(&app, kind, stderr, decoded.trim_end());
            line.clear();
        }
    })
}

pub fn spawn_captured(mut command: Command) -> Result<ManagedChild> {
    command.stdout(Stdio::piped()).stderr(Stdio::piped());
    let tool = command.as_std().get_program().to_string_lossy().into_owned();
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
    wrapped.spawn().map_err(|err| format!("Could not start {tool}: {err}"))
}

pub fn spawn(command: Command, app: &AppHandle, kind: LogKind) -> Result<ManagedChild> {
    let mut child = spawn_captured(command)?;
    if let Some(stdout) = child.stdout().take() {
        pipe_observed(app.clone(), stdout, kind, false, |_| {});
    }
    if let Some(stderr) = child.stderr().take() {
        pipe_observed(app.clone(), stderr, kind, true, |_| {});
    }
    Ok(child)
}

pub fn monitor(app: AppHandle, key: String, pid: u32) {
    tokio::spawn(async move {
        loop {
            sleep(Duration::from_millis(350)).await;
            let mut state = app.state::<crate::state::SharedState>().inner().lock().await;
            let Some(child) = state.children.get_mut(&key) else { return };
            if child.id() != Some(pid) {
                return;
            }
            if let Ok(Some(status)) = child.try_wait() {
                if let Some(mut child) = state.children.remove(&key) {
                    let _ = child.start_kill();
                }
                if key == "metro" {
                    state.metro_target = None;
                    state.metro_server = None;
                    let _ = app.emit("metro-running", false);
                    metro_message(&app, if status.success() { "info" } else { "error" }, &format!("Metro exited with {status}."));
                } else if key == "logcat" {
                    state.logcat_target = None;
                } else if key == "mobile-task" {
                    metro_message(&app, if status.success() { "info" } else { "error" },
                        &format!("React Native task finished with {status}."));
                } else if let Some(avd) = key.strip_prefix("avd:") {
                    state.emulators.remove(avd);
                    let _ = app.emit("devices-changed", ());
                }
                return;
            }
        }
    });
}

#[derive(Serialize)]
pub struct MetroProcess {
    pid: u32,
    port: u16,
    web: bool,
    android_error: Option<String>,
}

#[tauri::command]
pub async fn start_metro_and_run(
    app: AppHandle,
    state: State<'_>,
    project_path: String,
    device_id: String,
    restart: Option<bool>,
    platform: Option<String>,
    reset_cache: Option<bool>,
    port: Option<u16>,
    bundler_mode: Option<String>,
) -> Result<MetroProcess> {
    let root = fs::project_root(&state, Some(&project_path)).await?;
    let package = fs::package(&root).await?;
    let expo = match bundler_mode.as_deref().unwrap_or("auto") {
        "auto" => fs::is_expo(&package),
        "expo" => true,
        "react-native-cli" => false,
        _ => return Err("Unsupported Metro bundler mode.".into()),
    };
    if (expo && !fs::is_expo(&package)) ||
        (!expo && !package["dependencies"]["react-native"].is_string() && !package["devDependencies"]["react-native"].is_string())
    {
        return Err(if expo { "This project does not declare Expo." } else { "This project does not declare React Native." }.into());
    }
    let port = port.unwrap_or(METRO_PORT);
    if port == 0 { return Err("Metro port must be between 1 and 65535.".into()); }
    let platform = platform.as_deref().unwrap_or("Android");
    if !matches!(platform, "Android" | "iOS" | "Web") || (platform == "Web" && !expo) {
        return Err("Web launch requires an Expo project.".into());
    }
    let cwd = std::path::PathBuf::from(fs::strip_win_prefix(&root.to_string_lossy()));
    let web = expo && (platform == "Web" || cwd.ancestors().any(|directory| {
        directory.join("node_modules/react-dom/package.json").is_file()
    }));
    let serial = if platform == "Android" {
        if device_id.is_empty() {
            return Err("Select an Android emulator or connect an Android device.".into());
        }
        if device_id.starts_with("avd:") && emulator::device_serial(&state, &device_id).await.is_err() {
            emulator::boot_avd_device(app.clone(), state.clone(), device_id.clone(), None).await?;
        }
        Some(emulator::device_serial(&state, &device_id).await?)
    } else {
        None
    };
    let mut guard = state.lock().await;
    guard.ensure_active()?;
    if guard.project.as_ref() != Some(&root) {
        return Err("The active project changed.".into());
    }
    if restart != Some(true)
        && let Some((running_port, running_expo, running_web)) = guard.metro_server
        && running_port == port && running_expo == expo && (platform != "Web" || running_web)
        && let Some(pid) = guard.children.get("metro").and_then(|child| child.id())
    {
        if let Some(serial) = &serial {
            guard.metro_target = Some(serial.clone());
        }
        drop(guard);
        if platform == "Web" {
            wait_for_expo_web(port).await?;
        }
        let android_error = if let Some(serial) = serial {
            launch_on_device(&app, cwd, pid, serial, expo, port).await.err()
        } else {
            None
        };
        return Ok(MetroProcess { pid, port, web: running_web, android_error });
    }
    if guard.children.contains_key("metro") {
        for key in ["run-android", "metro"] {
            if let Some(mut child) = guard.children.remove(key) {
                if key == "metro" {
                    guard.metro_target = None;
                    guard.metro_server = None;
                    let _ = app.emit("metro-running", false);
                }
                let _ = child.start_kill();
                timeout(Duration::from_secs(4), child.wait())
                    .await
                    .map_err(|_| format!("Timed out stopping {key}."))?
                    .map_err(error)?;
            }
        }
    }
    let _available = std::net::TcpListener::bind(("127.0.0.1", port)).map_err(|err| format!("Metro port {port} is unavailable: {err}"))?;
    drop(_available);
    let mut run = command("npx");
    emulator::apply_sdk_env(&mut run);
    run.current_dir(&cwd).args(["--no-install", if expo { "expo" } else { "react-native" }, "start", "--port", &port.to_string()]);
    if expo {
        run.arg("--lan");
        if web {
            run.arg("--web");
            run.env("BROWSER", "none");
        } else if platform == "iOS" && cfg!(target_os = "macos") {
            run.arg("--ios");
        }
    }
    if reset_cache == Some(true) {
        run.arg(if expo { "--clear" } else { "--reset-cache" });
    }
    let child = spawn(run, &app, LogKind::Metro)?;
    let pid = child.id().ok_or("Metro exited before startup.")?;
    guard.children.insert("metro".into(), child);
    guard.metro_target = serial.clone();
    monitor(app.clone(), "metro".into(), pid);
    drop(guard);
    let ready = timeout(Duration::from_secs(60), async {
        loop {
            if state.lock().await.children.get("metro").and_then(|child| child.id()) != Some(pid) {
                return Err("Metro stopped before opening its port.".to_owned());
            }
            if tokio::net::TcpStream::connect(("127.0.0.1", port)).await.is_ok() {
                return Ok(());
            }
            sleep(Duration::from_millis(500)).await;
        }
    }).await;
    match ready {
        Ok(result) => result?,
        Err(_) => {
            let mut guard = state.lock().await;
            if guard.children.get("metro").and_then(|child| child.id()) == Some(pid)
                && let Some(mut child) = guard.children.remove("metro")
            {
                guard.metro_target = None;
                let _ = child.start_kill();
            }
            return Err("Metro did not open its port in time.".into());
        }
    }
    {
        let mut guard = state.lock().await;
        if guard.children.get("metro").and_then(|child| child.id()) != Some(pid) {
            return Err("Metro stopped before launch.".into());
        }
        guard.metro_server = Some((port, expo, web));
        let _ = app.emit("metro-running", true);
    }
    if platform == "Web" {
        wait_for_expo_web(port).await?;
    }
    let android_error = if let Some(serial) = serial {
        launch_on_device(&app, cwd, pid, serial, expo, port).await.err()
    } else {
        None
    };
    Ok(MetroProcess { pid, port, web, android_error })
}

async fn wait_for_expo_web(port: u16) -> Result<()> {
    let client = reqwest::Client::builder().no_proxy().timeout(Duration::from_secs(60)).build().map_err(error)?;
    let response = client.get(format!("http://127.0.0.1:{port}/"))
        .header(reqwest::header::ACCEPT, "text/html")
        .send().await.map_err(|err| format!("Expo Web did not respond: {err}"))?;
    if !response.status().is_success()
        || !response.headers().get(reqwest::header::CONTENT_TYPE)
            .and_then(|value| value.to_str().ok()).is_some_and(|value| value.starts_with("text/html"))
    {
        return Err(format!("Expo Web did not serve an HTML page (HTTP {}). Check the Expo web dependencies and Metro logs.", response.status()));
    }
    Ok(())
}

#[tauri::command]
pub fn expo_go_url(port: u16) -> Result<String> {
    let socket = std::net::UdpSocket::bind(("0.0.0.0", 0)).map_err(error)?;
    socket.connect(("192.0.2.1", 9)).map_err(error)?;
    let ip = socket.local_addr().map_err(error)?.ip();
    Ok(format!("exp://{ip}:{port}"))
}

async fn launch_on_device(app: &AppHandle, root: std::path::PathBuf, pid: u32, serial: String, expo: bool, metro_port: u16) -> Result<()> {
        let shared = app.state::<crate::state::SharedState>();
        let port = format!("tcp:{metro_port}");
        if shared.lock().await.children.get("metro").and_then(|child| child.id()) != Some(pid) {
            return Ok(());
        }
        emulator::adb_output(&serial, &["reverse", &port, &port]).await?;
        if expo {
            // Expo's launcher resolves the project's actual runtime and can
            // prepare Expo Go. It has no serial option, so only use it when
            // the selected emulator is the sole online Android target.
            let mut adb = emulator::adb();
            adb.args(["devices"]);
            let devices = output(adb).await?;
            let listing = String::from_utf8_lossy(&devices);
            let mut online = listing.lines().filter_map(|line| {
                let mut fields = line.split_whitespace();
                let id = fields.next()?;
                (fields.next() == Some("device")).then_some(id)
            });
            if serial.starts_with("emulator-") && online.next() == Some(serial.as_str()) && online.next().is_none() {
                let client = reqwest::Client::builder().no_proxy()
                    .redirect(reqwest::redirect::Policy::none())
                    .timeout(Duration::from_secs(150)).build().map_err(error)?;
                let response = client.post(format!("http://127.0.0.1:{metro_port}/_expo/open?platform=android"))
                    .send().await.map_err(|err| format!("Expo Android launcher did not respond: {err}"))?;
                let status = response.status();
                if response.headers().get(reqwest::header::CONTENT_TYPE)
                    .and_then(|value| value.to_str().ok()).is_some_and(|value| value.starts_with("application/json"))
                {
                    let reply: serde_json::Value = response.json().await.map_err(error)?;
                    if status.is_success() && reply.get("url").is_some() {
                        return Ok(());
                    }
                    if let Some(details) = reply["details"].as_str().or_else(|| reply["error"].as_str()) {
                        return Err(format!("Expo could not launch Android: {details}"));
                    }
                }
                // Older Expo CLI versions lack the launch endpoint.
            }
            let uri = format!("exp://127.0.0.1:{metro_port}");
            let result = emulator::adb_output(&serial, &["shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", &uri, "-p", "host.exp.exponent"])
                .await.map_err(|err| format!("Could not launch Expo Go on {serial}. Check that a compatible Expo Go is installed. {err}"))?;
            let reply = String::from_utf8_lossy(&result);
            if reply.contains("Error:") {
                return Err(format!("Android could not open the project. Make sure a compatible Expo Go is installed on {serial}. {}", reply.trim()));
            }
        } else {
            let mut guard = shared.lock().await;
            if guard.children.get("metro").and_then(|child| child.id()) != Some(pid) {
                return Ok(());
            }
            let mut run = command("npx");
            emulator::apply_sdk_env(&mut run);
            run.current_dir(root).args(["--no-install", "react-native", "run-android", "--no-packager", "--device", &serial, "--port", &metro_port.to_string()]);
            if let Some(mut previous) = guard.children.remove("run-android") {
                let _ = previous.start_kill();
                let _ = timeout(Duration::from_secs(4), previous.wait()).await;
            }
            let child = spawn(run, app, LogKind::Metro)?;
            if let Some(pid) = child.id() {
                guard.children.insert("run-android".into(), child);
                monitor(app.clone(), "run-android".into(), pid);
            }
        }
        Ok(())
}

#[tauri::command]
pub async fn fast_refresh_metro(state: State<'_>) -> Result<()> {
    let serial = state.lock().await.metro_target.clone().ok_or("Start Metro with a connected device first.")?;
    emulator::reload(&serial).await
}

#[tauri::command]
pub async fn run_mobile_task(app: AppHandle, state: State<'_>, project_path: String, task: String, device_id: Option<String>) -> Result<()> {
    let root = fs::project_root(&state, Some(&project_path)).await?;
    let package = fs::package(&root).await?;
    let expo = fs::is_expo(&package);
    let args: &[&str] = match task.as_str() {
        "check-expo" if expo => &["expo", "install", "--check"],
        "export-web" if expo => &["expo", "export", "--platform", "web"],
        "build-android" if expo => &["expo", "run:android", "--no-bundler"],
        "typecheck" if root.join("tsconfig.json").is_file() => &["tsc", "--noEmit"],
        _ => return Err("This task is unavailable for the current project.".into()),
    };
    let target = if task == "build-android" {
        let id = device_id.as_deref().filter(|id| !id.is_empty()).ok_or("Select a running Android device before building.")?;
        let serial = emulator::device_serial(&state, id).await?;
        let status = emulator::adb_output(&serial, &["get-state"]).await?;
        if String::from_utf8_lossy(&status).trim() != "device" {
            return Err("The selected Android device is offline.".into());
        }
        Some(serial)
    } else {
        None
    };
    let mut guard = state.lock().await;
    guard.ensure_active()?;
    if guard.project.as_ref() != Some(&root) {
        return Err("The active project changed.".into());
    }
    let key = "mobile-task";
    if guard.children.contains_key(key) {
        return Err("A React Native task is already running. See the Metro console.".into());
    }
    let cwd = fs::strip_win_prefix(&root.to_string_lossy());
    let mut run = command("npx");
    emulator::apply_sdk_env(&mut run);
    run.current_dir(cwd).env("CI", "1").arg("--no-install").args(args);
    if let Some(serial) = target {
        run.args(["--device", &serial]);
    }
    let child = spawn(run, &app, LogKind::Metro)?;
    let pid = child.id().ok_or("The React Native task exited before startup.")?;
    guard.children.insert(key.into(), child);
    monitor(app, key.into(), pid);
    Ok(())
}

#[tauri::command]
pub async fn run_npm_script(app: AppHandle, state: State<'_>, project_path: String, script_name: String) -> Result<()> {
    let root = fs::project_root(&state, Some(&project_path)).await?;
    if script_name.starts_with('-') || !fs::package(&root).await?["scripts"][&script_name].is_string() {
        return Err("Unknown npm script.".into());
    }
    let mut guard = state.lock().await;
    guard.ensure_active()?;
    if guard.project.as_ref() != Some(&root) {
        return Err("The active project changed.".into());
    }
    let mut run = command("npm");
    run.current_dir(root).args(["run-script", &script_name]);
    let child = spawn(run, &app, LogKind::Metro)?;
    let pid = child.id().ok_or("The npm script exited before startup.")?;
    let key = format!("script:{pid}");
    guard.children.insert(key.clone(), child);
    monitor(app, key, pid);
    Ok(())
}

#[tauri::command]
pub async fn start_logcat(app: AppHandle, state: State<'_>, device_id: Option<String>) -> Result<()> {
    let serial = match device_id {
        Some(id) => Some(emulator::device_serial(&state, &id).await?),
        None => None,
    };
    let mut guard = state.lock().await;
    guard.ensure_active()?;
    if guard.logcat_target == serial {
        return Ok(());
    }
    if let Some(mut child) = guard.children.remove("logcat") {
        let _ = child.start_kill();
    }
    guard.logcat_target = None;
    if let Some(serial) = serial {
        let mut run = emulator::adb();
        run.args(["-s", &serial, "logcat", "-v", "threadtime", "-T", "200"]);
        let child = spawn(run, &app, LogKind::Logcat)?;
        let pid = child.id().ok_or("Logcat exited before startup.")?;
        guard.children.insert("logcat".into(), child);
        guard.logcat_target = Some(serial);
        monitor(app, "logcat".into(), pid);
    }
    Ok(())
}

pub async fn stop(state: &mut AppState) {
    state.metro_target = None;
    state.metro_server = None;
    state.logcat_target = None;
    state.emulators.clear();
    state.scrcpy = None;
    let mut stream_tasks = Vec::with_capacity(state.streams.len());
    for (_, stream) in state.streams.drain() {
        let _ = stream.cancel.send(true);
        stream_tasks.push(stream.task);
    }
    let terminal = state.terminal.take();
    let terminal_shutdown = tokio::task::spawn_blocking(move || {
        if let Some(terminal) = terminal {
            let _ = terminal.terminate();
        }
    });
    let mut children = std::mem::take(&mut state.children);
    for child in children.values_mut() {
        let _ = child.start_kill();
    }
    let _ = timeout(Duration::from_secs(4), async {
        for mut task in stream_tasks {
            if timeout(Duration::from_millis(800), &mut task).await.is_err() {
                task.abort();
            }
        }
        for child in children.values_mut() {
            let _ = child.wait().await;
        }
        let _ = terminal_shutdown.await;
    }).await;
}

#[tauri::command]
pub async fn stop_all_processes(app: AppHandle, state: State<'_>) -> Result<()> {
    stop(&mut *state.lock().await).await;
    let _ = app.emit("metro-running", false);
    let _ = app.emit("devices-changed", ());
    let _ = app.emit("processes-stopped", ());
    Ok(())
}
