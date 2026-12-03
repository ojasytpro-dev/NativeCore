use super::process::{self, LogKind};
use crate::state::{Emulator, Result, ScrcpyBounds, ScrcpyDock, SharedState, State, StreamSession, error};
use serde::Serialize;
use std::{
    net::{SocketAddr, TcpListener},
    path::{Path, PathBuf},
    sync::{Arc, Mutex, RwLock, atomic::{AtomicU32, Ordering}},
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use tauri::{AppHandle, Emitter, Manager, ipc::{Channel, Response}, path::BaseDirectory};
use tauri_plugin_dialog::DialogExt;
use tokio::{
    io::{AsyncBufReadExt, AsyncRead, AsyncReadExt, BufReader},
    net::TcpStream,
    process::Command,
    sync::{Mutex as AsyncMutex, watch},
    task::JoinSet,
    time::{sleep, timeout},
};

const SCRCPY_SERVER_BYTES: &[u8] = include_bytes!("../../resources/scrcpy-server");
const SCRCPY_SERVER_VERSION: &str = "5.0.1";
static NEXT_CAPTURE: AtomicU32 = AtomicU32::new(0);

static SDK_PATH: RwLock<Option<PathBuf>> = RwLock::new(None);
static SCRCPY_OP_LOCK: AsyncMutex<()> = AsyncMutex::const_new(());

#[tauri::command]
pub async fn set_android_sdk_path(path: String) -> Result<()> {
    let root = if path.trim().is_empty() {
        None
    } else {
        let path = PathBuf::from(path.trim());
        if !path.is_absolute() || !tokio::fs::metadata(&path).await.is_ok_and(|metadata| metadata.is_dir()) {
            return Err("Enter the full path to an existing Android SDK folder.".into());
        }
        let adb = if cfg!(windows) { "adb.exe" } else { "adb" };
        if !tokio::fs::metadata(path.join("platform-tools").join(adb)).await.is_ok_and(|metadata| metadata.is_file()) {
            return Err("This SDK folder does not contain Android Platform-Tools (adb).".into());
        }
        Some(path)
    };
    *SDK_PATH.write().map_err(error)? = root;
    Ok(())
}

fn selected_sdk() -> Option<PathBuf> {
    SDK_PATH.read().ok()?.clone()
}

pub fn apply_sdk_env(command: &mut Command) {
    if let Some(sdk) = selected_sdk() {
        command.env("ANDROID_HOME", &sdk).env("ANDROID_SDK_ROOT", sdk);
    }
}

fn sdk_roots() -> Vec<PathBuf> {
    let mut roots = Vec::new();
    if let Some(sdk) = selected_sdk() {
        roots.push(sdk);
    }
    for key in ["ANDROID_HOME", "ANDROID_SDK_ROOT"] {
        if let Some(value) = std::env::var_os(key) {
            let path = PathBuf::from(value);
            if !roots.contains(&path) {
                roots.push(path);
            }
        }
    }
    #[cfg(windows)]
    if let Some(local) = std::env::var_os("LOCALAPPDATA").map(PathBuf::from).or_else(|| {
        std::env::var_os("USERPROFILE").map(|home| PathBuf::from(home).join("AppData").join("Local"))
    }) {
        let path = local.join("Android").join("Sdk");
        if !roots.contains(&path) {
            roots.push(path);
        }
    }
    roots
}

fn resolve_sdk_binary(tool: &str, folder: &str) -> Option<PathBuf> {
    let executable = if cfg!(windows) { format!("{tool}.exe") } else { tool.into() };
    sdk_roots()
        .into_iter()
        .map(|root| if folder.is_empty() { root.join(&executable) } else { root.join(folder).join(&executable) })
        .find(|path| path.is_file())
}

fn sdk_command(tool: &str, folder: &str) -> Command {
    let path = resolve_sdk_binary(tool, folder);
    let mut command = path.map_or_else(|| process::command(tool), |path| process::command(&path.to_string_lossy()));
    apply_sdk_env(&mut command);
    command
}

fn find_on_path(tool: &str) -> Option<PathBuf> {
    let executable = if cfg!(windows) { format!("{tool}.exe") } else { tool.into() };
    std::env::var_os("PATH").and_then(|paths| {
        std::env::split_paths(&paths)
            .map(|dir| dir.join(&executable))
            .find(|path| path.is_file())
    })
}

fn find_adb_binary() -> Option<PathBuf> {
    resolve_sdk_binary("adb", "platform-tools").or_else(|| find_on_path("adb"))
}

fn resolve_adb_path() -> Result<PathBuf> {
    let executable = if cfg!(windows) { "adb.exe" } else { "adb" };
    find_adb_binary().ok_or_else(|| {
        format!("Android Platform-Tools ({executable}) not found in Android SDK or PATH. Configure the Android SDK path in Settings.")
    })
}

fn adb_checked() -> Result<Command> {
    let path = resolve_adb_path()?;
    let mut command = process::command(&path.to_string_lossy());
    apply_sdk_env(&mut command);
    Ok(command)
}

pub fn adb() -> Command {
    let mut command = find_adb_binary().map_or_else(
        || process::command("adb"),
        |path| process::command(&path.to_string_lossy()),
    );
    apply_sdk_env(&mut command);
    command
}

pub async fn adb_output(serial: &str, args: &[&str]) -> Result<Vec<u8>> {
    let mut command = adb_checked()?;
    command.args(["-s", serial]).args(args);
    process::output(command).await
}

fn emulator() -> Command {
    sdk_command("emulator", "emulator")
}

fn resolve_scrcpy_binary() -> Option<PathBuf> {
    for folder in ["scrcpy", "platform-tools", "emulator", "tools", "cmdline-tools/latest/bin", ""] {
        if let Some(path) = resolve_sdk_binary("scrcpy", folder) {
            return Some(path);
        }
    }
    find_on_path("scrcpy")
}

fn scrcpy_command() -> (Command, Option<PathBuf>) {
    let resolved = resolve_scrcpy_binary();
    let mut command = match &resolved {
        Some(path) => process::command(&path.to_string_lossy()),
        None => process::command("scrcpy"),
    };
    apply_sdk_env(&mut command);
    if let Some(adb_path) = find_adb_binary() {
        command.env("ADB", adb_path);
    }
    (command, resolved)
}

async fn avds() -> Result<Vec<String>> {
    let mut command = emulator();
    command.arg("-list-avds");
    let bytes = process::output(command).await?;
    Ok(String::from_utf8_lossy(&bytes).lines().map(str::trim)
        .filter(|name| !name.is_empty()).map(str::to_owned).collect())
}

#[derive(Serialize)]
pub struct Device {
    id: String,
    name: String,
    #[serde(rename = "type")]
    kind: &'static str,
    platform: &'static str,
    state: &'static str,
    resolution: &'static str,
    #[serde(rename = "apiLevel", skip_serializing_if = "Option::is_none")]
    api_level: Option<String>,
    #[serde(rename = "systemImage", skip_serializing_if = "Option::is_none")]
    system_image: Option<String>,
    #[serde(rename = "gpuMode", skip_serializing_if = "Option::is_none")]
    gpu_mode: Option<&'static str>,
}

async fn connected() -> Result<Vec<Device>> {
    let mut command = adb_checked()?;
    command.args(["devices", "-l"]);
    let bytes = process::output(command).await?;
    let bytes = String::from_utf8_lossy(&bytes);
    Ok(bytes.lines().skip_while(|line| !line.starts_with("List of devices")).skip(1).filter_map(|line| {
        let mut fields = line.split_whitespace();
        let serial = fields.next()?;
        let state = fields.next()?;
        if !valid_serial(serial) {
            return None;
        }
        let name = fields.find_map(|field| field.strip_prefix("model:")).unwrap_or(serial).replace('_', " ");
        Some(Device {
            id: serial.into(), name, kind: if serial.starts_with("emulator-") { "avd" } else { "physical" },
            platform: "android", state: if state == "device" { "online" } else { "offline" }, resolution: "",
            api_level: None, system_image: None, gpu_mode: None,
        })
    }).collect())
}

fn valid_serial(id: &str) -> bool {
    !id.is_empty() && id.len() <= 256 && !id.starts_with('-')
        && id.bytes().all(|byte| byte.is_ascii_alphanumeric() || b"._:-[]".contains(&byte))
}

fn avd_root() -> Option<PathBuf> {
    std::env::var_os("ANDROID_AVD_HOME").map(PathBuf::from)
        .or_else(|| std::env::var_os("ANDROID_USER_HOME").map(|root| PathBuf::from(root).join("avd")))
        .or_else(|| ["USERPROFILE", "HOME"].into_iter().find_map(std::env::var_os)
            .map(|root| PathBuf::from(root).join(".android").join("avd")))
}

async fn read_avd_config(name: &str) -> Option<String> {
    if name.is_empty() || name.contains(['/', '\\', ':']) {
        return None;
    }
    let root = avd_root()?;
    tokio::fs::read_to_string(root.join(format!("{name}.avd")).join("config.ini")).await.ok()
}

fn config_value<'a>(config: &'a str, key: &str) -> Option<&'a str> {
    config.lines().filter_map(|line| line.split_once('='))
        .find_map(|(candidate, value)| (candidate.trim() == key).then_some(value.trim()))
        .filter(|value| !value.is_empty())
}

fn apply_avd_config(device: &mut Device, config: &str) {
    if let Some(display_name) = config_value(config, "avd.ini.displayname") {
        device.name = display_name.into();
    }
    let api = config_value(config, "target").and_then(|target| target.strip_prefix("android-"))
        .or_else(|| config_value(config, "image.sysdir.1").and_then(|path| path.split(['/', '\\'])
            .find_map(|segment| segment.strip_prefix("android-"))));
    device.api_level = api.map(|version| format!("API {version}"));
    let android = match api.and_then(|version| version.split('.').next()) {
        Some("36") => "Android 16 (Baklava)",
        Some("35") => "Android 15",
        Some("34") => "Android 14",
        _ => "Android",
    };
    device.system_image = Some(config_value(config, "abi.type").map_or_else(|| android.into(), |abi| format!("{android} | {abi}")));
}

async fn load_avd_metadata(device: &mut Device, avd_name: Option<&str>) {
    let Some(name) = avd_name.or_else(|| device.id.strip_prefix("avd:")) else { return; };
    let Some(config) = read_avd_config(name).await else { return; };
    apply_avd_config(device, &config);
}

fn parse_getprop_gpu_mode(props: &str) -> Option<&'static str> {
    let mut qemu_gles = None;
    let mut hardware_egl = None;
    let mut is_qemu = false;
    for line in props.lines() {
        let Some((key, value)) = line.split_once("]: [") else { continue; };
        let key = key.trim().trim_start_matches('[');
        let value = value.trim().trim_end_matches(']');
        match key {
            "ro.kernel.qemu.gles" | "qemu.gles" | "ro.boot.qemu.gles" => {
                if !value.is_empty() {
                    qemu_gles = Some(value);
                }
            }
            "ro.hardware.egl" => {
                if !value.is_empty() {
                    hardware_egl = Some(value);
                }
            }
            "ro.kernel.qemu" if value == "1" => is_qemu = true,
            _ => {}
        }
    }
    if hardware_egl.is_some_and(|egl| egl.to_ascii_lowercase().contains("swiftshader")) {
        return Some("auto");
    }
    match qemu_gles {
        Some("1") => return Some("host"),
        Some("0") => return Some("auto"),
        _ => {}
    }
    if hardware_egl.is_some_and(|egl| {
        let lower = egl.to_ascii_lowercase();
        lower == "emulation" || lower.contains("angle")
    }) {
        return Some("host");
    }
    is_qemu.then_some("auto")
}

async fn detect_emulator_gpu_mode(serial: &str, avd_name: Option<&str>) -> Option<&'static str> {
    if let Ok(Ok(output)) = timeout(Duration::from_secs(2), adb_output(serial, &["shell", "getprop"])).await {
        let props = String::from_utf8_lossy(&output);
        if let Some(mode) = parse_getprop_gpu_mode(&props) {
            return Some(mode);
        }
    }
    if let Some(name) = avd_name
        && let Some(config) = read_avd_config(name).await
        && let Some(mode) = config_value(&config, "hw.gpu.mode")
    {
        return Some(if mode.eq_ignore_ascii_case("host") { "host" } else { "auto" });
    }
    None
}

#[tauri::command]
pub async fn list_devices(state: State<'_>) -> Result<Vec<Device>> {
    let (installed, devices) = tokio::join!(avds(), connected());
    let (installed, mut devices) = match (installed, devices) {
        (Ok(installed), devices) => (installed, devices.unwrap_or_default()),
        (Err(_), Ok(devices)) => (Vec::new(), devices),
        (Err(emulator), Err(adb)) => return Err(format!("{adb}\n{emulator}")),
    };
    let managed_serials: Vec<String> = state.lock().await.emulators.values().map(|device| device.serial.clone()).collect();
    let mut external_probes = JoinSet::new();
    for (index, device) in devices.iter().enumerate() {
        if device.kind == "avd" && !managed_serials.contains(&device.id) {
            let serial = device.id.clone();
            let online = device.state == "online";
            external_probes.spawn(async move {
                let name = timeout(Duration::from_secs(2), adb_output(&serial, &["emu", "avd", "name"]))
                    .await
                    .ok()
                    .and_then(std::result::Result::ok)
                    .and_then(|bytes| String::from_utf8_lossy(&bytes).lines().next().map(|line| line.trim().to_owned()))
                    .filter(|name| !name.is_empty());
                let gpu_mode = if online {
                    detect_emulator_gpu_mode(&serial, name.as_deref()).await
                } else {
                    None
                };
                (index, name, gpu_mode)
            });
        }
    }
    let mut external_avds = Vec::new();
    while let Some(Ok((index, avd_name, gpu_mode))) = external_probes.join_next().await {
        if let Some(device) = devices.get_mut(index) {
            device.gpu_mode = gpu_mode;
            if let Some(ref name) = avd_name
                && installed.iter().any(|avd| avd == name)
            {
                device.name = name.clone();
                external_avds.push(name.clone());
                load_avd_metadata(device, Some(name)).await;
            }
        }
    }
    let state = state.lock().await;
    let mut installed: Vec<_> = installed.into_iter().filter(|name| !external_avds.contains(name)).map(|name| {
        let emulator = state.emulators.get(&name);
        let status = if let Some(emulator) = emulator {
            let online = emulator.ready && devices.iter().any(|device| device.id == emulator.serial && device.state == "online");
            devices.retain(|device| device.id != emulator.serial);
            if online { "online" } else { "booting" }
        } else {
            "offline"
        };
        Device { id: format!("avd:{name}"), name, kind: "avd", platform: "android", state: status, resolution: "", api_level: None, system_image: None, gpu_mode: emulator.map(|device| device.gpu_mode) }
    }).collect();
    drop(state);
    for device in &mut installed {
        load_avd_metadata(device, None).await;
    }
    installed.append(&mut devices);
    Ok(installed)
}

pub async fn device_serial(state: &State<'_>, id: &str) -> Result<String> {
    if let Some(name) = id.strip_prefix("avd:") {
        return state.lock().await.emulators.get(name).map(|emulator| emulator.serial.clone())
            .ok_or_else(|| "Boot this AVD first.".into());
    }
    if !valid_serial(id) {
        return Err("Invalid Android device ID.".into());
    }
    Ok(id.into())
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Booted {
    gpu_mode: &'static str,
}

fn reserve_port_pair() -> Result<(TcpListener, TcpListener)> {
    (5554..=5584).step_by(2).find_map(|port| {
        let console = TcpListener::bind(("127.0.0.1", port)).ok()?;
        let adb = TcpListener::bind(("127.0.0.1", port + 1)).ok()?;
        Some((console, adb))
    }).ok_or_else(|| "No Android emulator console port is available.".into())
}

#[tauri::command]
pub async fn boot_avd_device(app: AppHandle, state: State<'_>, avd_id: String, boot_mode: Option<String>) -> Result<Booted> {
    let avd = avd_id.strip_prefix("avd:").ok_or("Select an installed AVD.")?;
    if !avds().await?.iter().any(|name| name == avd) || avd.starts_with('-') {
        return Err("The requested AVD is not installed.".into());
    }
    let boot_flags: &[&str] = match boot_mode.as_deref().unwrap_or("normal") {
        "normal" => &[],
        "cold" => &["-no-snapshot-load"],
        "wipe" => &["-wipe-data", "-no-snapshot"],
        _ => return Err("Unsupported AVD boot mode.".into()),
    };
    let mut acceleration = emulator();
    acceleration.arg("-accel-check");
    let check = timeout(Duration::from_secs(8), acceleration.output()).await
        .map_err(|_| "Android emulator acceleration check timed out.")?.map_err(error)?;
    if !check.status.success() {
        let output = String::from_utf8_lossy(&check.stdout);
        let reason = output.lines().find(|line| {
            let line = line.trim();
            !line.is_empty() && line != "accel:" && line != "accel" && line.parse::<i32>().is_err()
        }).unwrap_or("The emulator did not detect a usable hypervisor.");
        let setup = if cfg!(windows) {
            "Enable Intel VT-x or AMD-V in UEFI, ensure Windows Hypervisor Platform is enabled, and restart Windows."
        } else {
            "Enable system virtualization and configure the Android Emulator hypervisor."
        };
        return Err(format!("Android hardware acceleration is unavailable. {reason}. {setup}"));
    }
    let key = format!("avd:{avd}");
    let mut previous_pid = None;
    for gpu_mode in ["host", "auto"] {
        let mut guard = state.lock().await;
        guard.ensure_active()?;
        let current_pid = guard.emulators.get(avd).map(|emulator| emulator.pid);
        if current_pid != previous_pid {
            return Err(if previous_pid.is_some() { "Emulator startup was cancelled." } else { "This AVD is already running or booting." }.into());
        }
        if previous_pid.is_some() {
            guard.children.remove(&key);
            guard.emulators.remove(avd);
        }
        let ports = reserve_port_pair()?;
        let console_port = ports.0.local_addr().map_err(error)?.port();
        let serial = format!("emulator-{console_port}");
        let mut run = emulator();
        run.args(["-avd", avd, "-no-window", "-port", &console_port.to_string(),
            "-gpu", gpu_mode, "-no-boot-anim", "-no-audio", "-cores", "4", "-memory", "2048", "-netfast"]);
        run.args(boot_flags);
        drop(ports);
        let mut child = process::spawn_captured(run)?;
        let pid = child.id().ok_or("The emulator exited before startup.")?;
        let attempt_started = Instant::now();
        let diagnostics = Arc::new(Mutex::new(BootDiagnostics::default()));
        let mut readers = Vec::new();
        let observe_stdout = {
            let diagnostics = diagnostics.clone();
            move |line: &str| {
                if let Ok(mut diagnostics) = diagnostics.lock() {
                    diagnostics.observe(line);
                }
            }
        };
        let observe_stderr = {
            let diagnostics = diagnostics.clone();
            let app_logcat = app.clone();
            move |line: &str| {
                if let Ok(mut diagnostics) = diagnostics.lock() {
                    diagnostics.observe(line);
                }
                let trimmed = line.trim();
                if !trimmed.is_empty() {
                    let lower = trimmed.to_ascii_lowercase();
                    let level = if ["error", "fatal", "critical", "fail", "failed", "crash", "abort", "panic"]
                        .iter()
                        .any(|marker| lower.contains(marker))
                    {
                        "error"
                    } else {
                        "warn"
                    };
                    process::logcat_message(&app_logcat, level, "Emulator", trimmed);
                }
            }
        };
        if let Some(stdout) = child.stdout().take() {
            readers.push(process::pipe_observed(app.clone(), stdout, LogKind::Emulator, false, observe_stdout));
        }
        if let Some(stderr) = child.stderr().take() {
            readers.push(process::pipe_observed(app.clone(), stderr, LogKind::Emulator, true, observe_stderr));
        }
        guard.children.insert(key.clone(), child);
        guard.emulators.insert(avd.into(), Emulator { serial: serial.clone(), gpu_mode, pid, ready: false });
        drop(guard);
        let _ = app.emit("devices-changed", ());

        let boot = timeout(Duration::from_secs(180), async {
            loop {
                {
                    let mut guard = state.lock().await;
                    guard.ensure_active()?;
                    let child = guard.children.get_mut(&key).filter(|child| child.id() == Some(pid))
                        .ok_or("Emulator startup was cancelled.")?;
                    if let Some(status) = child.try_wait().map_err(error)? {
                        return Ok::<_, String>(Some(status));
                    }
                }
                if adb_output(&serial, &["shell", "getprop", "sys.boot_completed"]).await
                    .is_ok_and(|value| String::from_utf8_lossy(&value).trim() == "1")
                {
                    let mut guard = state.lock().await;
                    let emulator = guard.emulators.get_mut(avd).filter(|device| device.pid == pid)
                        .ok_or("Emulator startup was cancelled.")?;
                    emulator.ready = true;
                    return Ok(None);
                }
                sleep(Duration::from_millis(650)).await;
            }
        }).await;

        let reason = match boot {
            Ok(Ok(None)) => {
                process::monitor(app.clone(), key.clone(), pid);
                let _ = app.emit("devices-changed", ());
                return Ok(Booted { gpu_mode });
            }
            Ok(Ok(Some(status))) => {
                // The child can exit before its last graphics diagnostic reaches the log readers.
                let _ = timeout(Duration::from_millis(500), async {
                    for reader in readers { let _ = reader.await; }
                }).await;
                let details = diagnostics.lock().map_err(error)?;
                if gpu_mode == "host" && details.should_retry_auto(status, attempt_started.elapsed()) {
                    previous_pid = Some(pid);
                    process::metro_message(&app, "warn", "Host GPU initialization failed. Retrying with GPU Auto.");
                    continue;
                }
                details.last_error.clone().unwrap_or_else(|| format!("The emulator exited during startup ({status})."))
            }
            Ok(Err(reason)) => reason,
            Err(_) => "The emulator did not finish booting within three minutes.".into(),
        };
        let mut guard = state.lock().await;
        if guard.emulators.get(avd).is_some_and(|device| device.pid == pid) {
            guard.emulators.remove(avd);
            if let Some(mut child) = guard.children.remove(&key) {
                let _ = child.start_kill();
            }
        }
        let _ = app.emit("devices-changed", ());
        return Err(reason);
    }
    unreachable!("the auto GPU attempt always completes startup or returns an error")
}

#[derive(Default)]
struct BootDiagnostics {
    graphics_failure: bool,
    graphics_hint: bool,
    last_error: Option<String>,
}

impl BootDiagnostics {
    fn observe(&mut self, message: &str) {
        const GRAPHICS_MARKERS: &[&str] = &[
            "gpu", "opengl", "gles", "egl", "wgl", "glx", "libgl", "emugl",
            "gl:", "gl ", "[gl]", ".gl", "angle", "vulkan", "vkcreate", "vk_",
            "d3d", "dxgi", "direct3d", "directx", "dx11", "dx12", "qt", "qpa",
            "driver", "graphics", "renderer", "render", "swiftshader", "lavapipe",
            "mesa", "swapchain", "framebuffer", "shader", "glcontext", "hwui",
            "goldfish", "gpu host", "host gpu", "-gpu host",
        ];
        const FAILURE_MARKERS: &[&str] = &[
            "error", "fatal", "critical", "fail", "failed", "failure",
            "could not", "cannot", "can't", "unable", "unsupported",
            "not supported", "unavailable", "crash", "abort", "aborted",
            "segmentation", "segfault", "panic", "exception", "incompatible",
            "invalid", "missing", "broken", "denied", "rejected",
            "no suitable", "falling back", "fallback",
        ];

        let lower = message.to_ascii_lowercase();
        let has_graphics = GRAPHICS_MARKERS.iter().any(|marker| lower.contains(marker));
        let failed = FAILURE_MARKERS.iter().any(|marker| lower.contains(marker));
        if has_graphics {
            self.graphics_hint = true;
        }
        if failed {
            self.last_error = Some(message.to_owned());
            if has_graphics || self.graphics_hint {
                self.graphics_failure = true;
            }
        } else if has_graphics && lower.contains("warn") {
            self.graphics_failure = true;
        }
    }

    fn should_retry_auto(&self, status: std::process::ExitStatus, elapsed: Duration) -> bool {
        const NON_GRAPHICS_BLOCKERS: &[&str] = &[
            "already running",
            "another emulator instance",
            "multiple emulators",
            "unknown avd",
            "not enough space",
            "no space left",
            "disk space",
        ];
        if status.success() {
            return false;
        }
        if self.last_error.as_ref().is_some_and(|err| {
            let lower = err.to_ascii_lowercase();
            NON_GRAPHICS_BLOCKERS.iter().any(|blocker| lower.contains(blocker))
        }) {
            return false;
        }
        self.graphics_failure
            || self.graphics_hint
            || elapsed < Duration::from_secs(5)
            || (elapsed < Duration::from_secs(25) && self.last_error.is_none())
    }
}

async fn capture(serial: &str) -> Result<Vec<u8>> {
    let bytes = adb_output(serial, &["exec-out", "screencap", "-p"]).await?;
    if bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
        Ok(bytes)
    } else {
        Err("Android did not return a PNG screenshot.".into())
    }
}

fn parse_display_dimensions(output: &str) -> Option<(u32, u32)> {
    output.lines().rev()
        .filter_map(|line| line.split_once(": ").map(|(_, size)| size.trim()))
        .find_map(|size| {
            let (width, height) = size.split_once('x')?;
            Some((width.parse().ok()?, height.parse().ok()?))
        })
        .filter(|&(width, height)| width > 0 && height > 0)
}

fn target_stream_size(width: u32, height: u32) -> String {
    let (short, long) = (width.min(height), width.max(height));
    let (scaled_short, scaled_long) = if short > 720 {
        let scaled_long = (((long as f64 * 720.0 / short as f64) / 8.0).round() as u32 * 8).max(16);
        (720, scaled_long)
    } else {
        ((short & !1).max(16), (long & !1).max(16))
    };
    if width > height {
        format!("{scaled_long}x{scaled_short}")
    } else {
        format!("{scaled_short}x{scaled_long}")
    }
}

async fn stream_size(serial: &str) -> Option<String> {
    let bytes = timeout(
        Duration::from_millis(1500),
        adb_output(serial, &["shell", "wm size; settings get system user_rotation"]),
    ).await.ok()?.ok()?;
    let text = String::from_utf8_lossy(&bytes);
    let (mut width, mut height) = parse_display_dimensions(&text)?;
    let rotated = text.lines().rev()
        .map(str::trim)
        .find(|line| !line.is_empty() && !line.contains("size:"))
        .is_some_and(|rotation| matches!(rotation, "1" | "3"));
    if rotated {
        std::mem::swap(&mut width, &mut height);
    }
    Some(target_stream_size(width, height))
}

async fn wait_cancelled(cancel: &mut watch::Receiver<bool>) {
    while !*cancel.borrow() {
        if cancel.changed().await.is_err() {
            std::future::pending::<()>().await;
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum VideoTransport {
    ExecOut,
    ShellPty,
}

fn find_start_codes(bytes: &[u8]) -> Vec<(usize, usize)> {
    let mut codes = Vec::new();
    let mut i = 0;
    while i + 2 < bytes.len() {
        if bytes[i] == 0 && bytes[i + 1] == 0 {
            if i + 3 < bytes.len() && bytes[i + 2] == 0 && bytes[i + 3] == 1 {
                codes.push((i, 4));
                i += 4;
                continue;
            }
            if bytes[i + 2] == 1 {
                codes.push((i, 3));
                i += 3;
                continue;
            }
        }
        i += 1;
    }
    codes
}

#[derive(Default)]
struct AnnexBFramer {
    pending: Vec<u8>,
    sps: Option<Vec<u8>>,
    pps: Option<Vec<u8>>,
    started: bool,
}

impl AnnexBFramer {
    fn write_nal(nal: &[u8], out: &mut Vec<u8>) {
        out.extend_from_slice(&[0, 0, 0, 1]);
        out.extend_from_slice(nal);
    }

    fn emit_nal(&mut self, nal: &[u8], out: &mut Vec<u8>) {
        if nal.is_empty() {
            return;
        }
        let nal_type = nal[0] & 0x1f;
        match nal_type {
            7 => self.sps = Some(nal.to_vec()),
            8 => self.pps = Some(nal.to_vec()),
            5 => {
                if let (Some(sps), Some(pps)) = (&self.sps, &self.pps) {
                    Self::write_nal(sps, out);
                    Self::write_nal(pps, out);
                }
                Self::write_nal(nal, out);
            }
            1 => Self::write_nal(nal, out),
            _ => Self::write_nal(nal, out),
        }
    }

    fn push(&mut self, chunk: &[u8]) -> Result<Vec<u8>> {
        self.pending.extend_from_slice(chunk);
        if self.pending.len() > 8 * 1024 * 1024 {
            return Err("Android sent an oversized H.264 NAL unit.".into());
        }
        let codes = find_start_codes(&self.pending);
        if codes.is_empty() {
            if !self.started && self.pending.len() > 3 {
                let keep_from = self.pending.len() - 3;
                self.pending.drain(..keep_from);
            }
            return Ok(Vec::new());
        }
        self.started = true;
        let mut out = Vec::new();
        for pair in codes.windows(2) {
            let (off, prefix) = pair[0];
            let (next_off, _) = pair[1];
            if next_off > off + prefix {
                let nal = self.pending[off + prefix..next_off].to_vec();
                self.emit_nal(&nal, &mut out);
            }
        }
        let (last_off, _) = codes[codes.len() - 1];
        if last_off > 0 {
            self.pending.drain(..last_off);
        }
        Ok(out)
    }

    fn has_pending_slice(&self) -> bool {
        if !self.started {
            return false;
        }
        let codes = find_start_codes(&self.pending);
        let Some(&(off, prefix)) = codes.last() else {
            return false;
        };
        if self.pending.len() <= off + prefix {
            return false;
        }
        matches!(self.pending[off + prefix] & 0x1f, 1 | 5)
    }

    fn flush(&mut self) -> Vec<u8> {
        let mut out = Vec::new();
        if self.started {
            let codes = find_start_codes(&self.pending);
            for pair in codes.windows(2) {
                let (off, prefix) = pair[0];
                let (next_off, _) = pair[1];
                if next_off > off + prefix {
                    let nal = self.pending[off + prefix..next_off].to_vec();
                    self.emit_nal(&nal, &mut out);
                }
            }
            if let Some(&(last_off, last_prefix)) = codes.last()
                && self.pending.len() > last_off + last_prefix
            {
                let nal = self.pending[last_off + last_prefix..].to_vec();
                self.emit_nal(&nal, &mut out);
            }
        }
        self.pending.clear();
        self.started = false;
        out
    }
}

fn preview_text(bytes: &[u8]) -> String {
    let text = String::from_utf8_lossy(bytes);
    let collapsed: String = text.split_whitespace().collect::<Vec<_>>().join(" ");
    let mut preview: String = collapsed.chars().take(120).collect();
    if collapsed.chars().count() > 120 {
        preview.push_str("...");
    }
    preview
}

async fn verify_device_online(serial: &str) -> Result<()> {
    let mut command = adb_checked()?;
    command.arg("devices");
    let bytes = timeout(Duration::from_secs(4), process::output(command))
        .await
        .map_err(|_| format!("Timed out checking adb status for '{serial}'."))??;
    let output = String::from_utf8_lossy(&bytes);
    for line in output.lines().skip_while(|line| !line.starts_with("List of devices")).skip(1) {
        let mut fields = line.split_whitespace();
        let Some(candidate) = fields.next() else { continue; };
        let Some(dev_state) = fields.next() else { continue; };
        if candidate == serial {
            return match dev_state {
                "device" => Ok(()),
                "offline" => Err(format!("Device '{serial}' is offline.")),
                "unauthorized" => Err(format!("Device '{serial}' is unauthorized. Accept the USB debugging prompt on the device.")),
                other => Err(format!("Device '{serial}' is {other}.")),
            };
        }
    }
    Err(format!("Device '{serial}' is not connected."))
}

async fn ensure_device_booted_and_awake(serial: &str) -> Result<()> {
    let booted = timeout(
        Duration::from_secs(2),
        adb_output(serial, &["shell", "getprop", "sys.boot_completed"]),
    )
    .await
    .map_err(|_| format!("Timed out verifying Android boot state on '{serial}'."))??;
    if String::from_utf8_lossy(&booted).trim() != "1" {
        return Err(format!("Device '{serial}' has not finished booting yet."));
    }
    let _ = timeout(
        Duration::from_secs(2),
        adb_output(serial, &["shell", "input keyevent 224; input swipe 10 10 10 12 20"]),
    )
    .await;
    Ok(())
}

async fn resolve_scrcpy_server(app: &AppHandle) -> Result<PathBuf> {
    if let Ok(path) = app.path().resolve("resources/scrcpy-server", BaseDirectory::Resource)
        && path.is_file()
    {
        return Ok(path);
    }
    let manifest_path = Path::new(env!("CARGO_MANIFEST_DIR")).join("resources").join("scrcpy-server");
    if manifest_path.is_file() {
        return Ok(manifest_path);
    }
    if let Some(binary) = resolve_scrcpy_binary()
        && let Some(dir) = binary.parent()
    {
        for candidate in ["scrcpy-server", "scrcpy-server.jar"] {
            let path = dir.join(candidate);
            if path.is_file() {
                return Ok(path);
            }
        }
    }
    let cache_root = app.path().app_cache_dir().unwrap_or_else(|_| std::env::temp_dir());
    let _ = tokio::fs::create_dir_all(&cache_root).await;
    let extracted = cache_root.join(format!("nativecore-scrcpy-server-{SCRCPY_SERVER_VERSION}"));
    let matches_len = tokio::fs::metadata(&extracted)
        .await
        .is_ok_and(|meta| meta.is_file() && meta.len() == SCRCPY_SERVER_BYTES.len() as u64);
    if !matches_len {
        let tmp = cache_root.join(format!("nativecore-scrcpy-server-{SCRCPY_SERVER_VERSION}.tmp"));
        tokio::fs::write(&tmp, SCRCPY_SERVER_BYTES).await.map_err(error)?;
        tokio::fs::rename(&tmp, &extracted).await.map_err(error)?;
    }
    Ok(extracted)
}

async fn remove_adb_forward(serial: &str, port: u16) {
    if let Ok(mut cmd) = adb_checked() {
        cmd.args(["-s", serial, "forward", "--remove", &format!("tcp:{port}")]);
        let _ = timeout(Duration::from_secs(2), process::output(cmd)).await;
    }
}

struct ForwardGuard {
    serial: String,
    port: u16,
    active: bool,
}

impl ForwardGuard {
    fn new(serial: String, port: u16) -> Self {
        Self { serial, port, active: true }
    }

    async fn cleanup(&mut self) {
        if self.active {
            remove_adb_forward(&self.serial, self.port).await;
            self.active = false;
        }
    }
}

impl Drop for ForwardGuard {
    fn drop(&mut self) {
        if !self.active {
            return;
        }
        self.active = false;
        let serial = std::mem::take(&mut self.serial);
        let port = self.port;
        if let Ok(handle) = tokio::runtime::Handle::try_current() {
            handle.spawn(async move {
                remove_adb_forward(&serial, port).await;
            });
        } else if let Ok(adb_path) = resolve_adb_path() {
            let mut cmd = std::process::Command::new(adb_path);
            cmd.args(["-s", &serial, "forward", "--remove", &format!("tcp:{port}")]);
            #[cfg(windows)]
            {
                use std::os::windows::process::CommandExt;
                cmd.creation_flags(0x08000000);
            }
            let _ = cmd.output();
        }
    }
}

fn pipe_scrcpy_server_log(
    app: AppHandle,
    stream: impl AsyncRead + Unpin + Send + 'static,
    stderr: bool,
    last_diag: Arc<Mutex<Option<String>>>,
) -> tokio::task::JoinHandle<()> {
    tokio::spawn(async move {
        let mut reader = BufReader::new(stream);
        let mut line = Vec::new();
        while let Ok(count) = reader.read_until(b'\n', &mut line).await {
            if count == 0 {
                break;
            }
            let text = String::from_utf8_lossy(&line).trim().to_owned();
            line.clear();
            if text.is_empty() {
                continue;
            }
            let lower = text.to_ascii_lowercase();
            let level = if stderr
                || ["error", "exception", "fatal", "failed", "abort"]
                    .iter()
                    .any(|marker| lower.contains(marker))
            {
                "error"
            } else if lower.contains("warn") {
                "warn"
            } else {
                "info"
            };
            if level == "error" || stderr {
                if let Ok(mut diag) = last_diag.lock() {
                    *diag = Some(text.clone());
                }
            }
            process::metro_message(&app, level, &format!("[scrcpy-server] {text}"));
            process::logcat_message(&app, level, "scrcpy-server", &text);
        }
    })
}

async fn run_cancellable_adb(
    serial: &str,
    args: &[&str],
    cancel: &mut watch::Receiver<bool>,
    timeout_dur: Duration,
) -> Result<Option<(Vec<u8>, String, std::process::ExitStatus)>> {
    let mut command = adb_checked()?;
    command.args(["-s", serial]).args(args);
    let mut child = process::spawn_captured(command)?;
    let mut stdout = child.stdout().take().ok_or("adb stdout is unavailable.")?;
    let mut stderr = child.stderr().take().ok_or("adb stderr is unavailable.")?;
    let outcome = {
        let read_out = async {
            let mut bytes = Vec::new();
            stdout.read_to_end(&mut bytes).await.map_err(error)?;
            Ok::<_, String>(bytes)
        };
        let read_err = async {
            let mut bytes = Vec::new();
            stderr.read_to_end(&mut bytes).await.map_err(error)?;
            Ok::<_, String>(String::from_utf8_lossy(&bytes).trim().to_owned())
        };
        let wait_child = async { child.wait().await.map_err(error) };
        let run_child = async {
            timeout(timeout_dur, async {
                tokio::try_join!(read_out, read_err, wait_child)
            })
            .await
            .map_err(|_| format!("adb {} timed out on '{serial}'.", args.first().copied().unwrap_or("command")))?
        };
        tokio::select! {
            biased;
            _ = wait_cancelled(cancel) => None,
            result = run_child => Some(result),
        }
    };
    let Some(result) = outcome else {
        let _ = child.start_kill();
        let _ = timeout(Duration::from_millis(500), child.wait()).await;
        return Ok(None);
    };
    match result {
        Ok(triple) => Ok(Some(triple)),
        Err(err) => {
            let _ = child.start_kill();
            let _ = timeout(Duration::from_millis(300), child.wait()).await;
            Err(err)
        }
    }
}

async fn scrcpy_server_video(
    app: &AppHandle,
    serial: &str,
    frames: &Channel<Response>,
    cancel: &mut watch::Receiver<bool>,
    sent_any: &mut bool,
    stream_id: &str,
) -> Result<()> {
    // A fresh scrcpy socket keeps reconnects isolated from a previous capture
    // or an independently running scrcpy client on the same phone.
    let seed = SystemTime::now().duration_since(UNIX_EPOCH).unwrap_or_default().as_micros() as u32;
    let capture = (seed ^ NEXT_CAPTURE.fetch_add(1, Ordering::Relaxed) ^ std::process::id()) & 0x7fff_ffff;
    let socket = format!("localabstract:scrcpy_{capture:08x}");
    let capture_arg = format!("scid={capture:08x}");
    let remote = "/data/local/tmp/nativecore-scrcpy-server-5.0.1.jar";
    let classpath = format!("CLASSPATH={remote}");
    let server_path = resolve_scrcpy_server(app).await?;
    let server_str = server_path.to_string_lossy().into_owned();
    let Some((out, err, status)) = run_cancellable_adb(
        serial,
        &["push", &server_str, remote],
        cancel,
        Duration::from_secs(10),
    ).await? else {
        return Ok(());
    };
    if !status.success() {
        let detail = if err.is_empty() { preview_text(&out) } else { err };
        return Err(format!("adb push scrcpy-server failed ({status}): {detail}"));
    }

    // Once requested, collect the allocated port even if the stream is
    // cancelled so the scoped guard can always release the forward.
    let (_keep_alive, mut setup) = watch::channel(false);
    let Some((out, err, status)) = run_cancellable_adb(
        serial,
        &["forward", "tcp:0", &socket],
        &mut setup,
        Duration::from_secs(4),
    ).await? else {
        return Ok(());
    };
    if !status.success() {
        let detail = if err.is_empty() { preview_text(&out) } else { err };
        return Err(format!("adb forward failed ({status}): {detail}"));
    }
    let port = std::str::from_utf8(&out).map_err(error)?.trim().parse::<u16>().map_err(error)?;
    let mut forward_guard = ForwardGuard::new(serial.to_owned(), port);
    if *cancel.borrow() {
        forward_guard.cleanup().await;
        return Ok(());
    }

    let emulator = serial.starts_with("emulator-");
    let mut command = adb_checked()?;
    command.args([
        "-s",
        serial,
        "shell",
        &classpath,
        "app_process",
        "/",
        "com.genymobile.scrcpy.Server",
        SCRCPY_SERVER_VERSION,
        &capture_arg,
        "tunnel_forward=true",
        "video_codec=h264",
        // Leave headroom for the emulator's nominal 60 Hz display. MediaCodec's
        // encoder limiter can discard every second frame when VSYNC intervals
        // fluctuate just below 16.67 ms.
        if emulator { "max_fps=65" } else { "max_fps=60" },
        // The dock is normally about 300 CSS pixels wide. A 720-pixel long
        // edge keeps the guest's software AVC encoder around 0.23 MP/frame.
        if emulator { "max_size=720" } else { "max_size=960" },
        "video_bit_rate=4000000",
        if emulator {
            "video_codec_options=operating-rate:float=60,priority:int=0,i-frame-interval:int=1,repeat-previous-frame-after:long=1000000"
        } else {
            "video_codec_options=operating-rate:float=60,priority:int=0"
        },
        "audio=false",
        "control=false",
        "send_frame_meta=true",
        "send_device_meta=false",
        "send_stream_meta=false",
        "send_dummy_byte=true",
        "cleanup=false",
        "log_level=info",
    ]);
    let mut child = process::spawn_captured(command)?;
    let last_diag = Arc::new(Mutex::new(None::<String>));
    let mut readers = Vec::new();
    if let Some(stdout) = child.stdout().take() {
        readers.push(pipe_scrcpy_server_log(app.clone(), stdout, false, last_diag.clone()));
    }
    if let Some(stderr) = child.stderr().take() {
        readers.push(pipe_scrcpy_server_log(app.clone(), stderr, true, last_diag.clone()));
    }

    let result: Result<()> = async {
        let addr = SocketAddr::from(([127, 0, 0, 1], port));
        let mut ready_byte = [0u8; 1];
        let connect_deadline = Instant::now() + Duration::from_secs(15);

        let mut stream = loop {
            if *cancel.borrow() {
                return Ok(());
            }
            if let Some(status) = child.try_wait().map_err(error)? {
                let _ = timeout(Duration::from_millis(250), async {
                    for reader in readers.drain(..) {
                        let _ = reader.await;
                    }
                }).await;
                let detail = last_diag.lock().ok().and_then(|d| d.clone());
                return Err(detail.unwrap_or_else(|| format!("scrcpy-server exited ({status}).")));
            }
            let remaining = connect_deadline.saturating_duration_since(Instant::now());
            if remaining.is_zero() {
                return Err("scrcpy-server did not accept the video socket within 15s.".into());
            }
            match TcpStream::connect(addr).await {
                Ok(candidate) => {
                    let connected_count = loop {
                        let step_timeout = connect_deadline
                            .saturating_duration_since(Instant::now())
                            .min(Duration::from_millis(120));
                        if step_timeout.is_zero() {
                            break None;
                        }
                        enum FirstStep {
                            Cancelled,
                            Read(std::io::Result<usize>),
                            Tick,
                        }
                        let step = tokio::select! {
                            biased;
                            _ = wait_cancelled(cancel) => FirstStep::Cancelled,
                            res = candidate.peek(&mut ready_byte) => FirstStep::Read(res),
                            _ = sleep(step_timeout) => FirstStep::Tick,
                        };
                        match step {
                            FirstStep::Cancelled => return Ok(()),
                            FirstStep::Read(Ok(0)) | FirstStep::Read(Err(_)) => break None,
                            FirstStep::Read(Ok(count)) => break Some(count),
                            FirstStep::Tick => {
                                if let Some(status) = child.try_wait().map_err(error)? {
                                    let _ = timeout(Duration::from_millis(250), async {
                                        for reader in readers.drain(..) {
                                            let _ = reader.await;
                                        }
                                    }).await;
                                    let detail = last_diag.lock().ok().and_then(|d| d.clone());
                                    return Err(detail.unwrap_or_else(|| format!("scrcpy-server exited ({status}).")));
                                }
                            }
                        }
                    };
                    if connected_count.is_some() {
                        break candidate;
                    }
                }
                Err(_) => {}
            }
            if Instant::now() >= connect_deadline {
                return Err("scrcpy-server did not accept the video socket within 15s.".into());
            }
            tokio::select! {
                biased;
                _ = wait_cancelled(cancel) => return Ok(()),
                _ = sleep(Duration::from_millis(40)) => {}
            }
        };

        // The handshake arrives before MediaCodec produces its first output.
        // Consume it here instead of treating an idle encoder as a failed socket.
        stream.read_exact(&mut ready_byte).await.map_err(error)?;
        if ready_byte != [0] {
            return Err("scrcpy sent an invalid video handshake.".into());
        }
        let _ = app.emit("device-stream-ready", serde_json::json!({ "streamId": stream_id, "source": "scrcpy" }));

        loop {
            // scrcpy's 12-byte frame header marks the exact access unit boundary.
            // This avoids waiting for the next frame or guessing with an idle timer.
            let mut header = [0u8; 12];
            tokio::select! {
                _ = wait_cancelled(cancel) => return Ok(()),
                status = child.wait() => return Err(format!("scrcpy-server exited ({}).", status.map_err(error)?)),
                result = stream.read_exact(&mut header) => result.map_err(error)?,
            };
            let size = u32::from_be_bytes(header[8..12].try_into().expect("four-byte frame size")) as usize;
            if size == 0 || size > 4 * 1024 * 1024 {
                return Err("scrcpy sent an invalid video packet size.".into());
            }
            let mut packet = vec![0u8; size + 12];
            packet[..4].copy_from_slice(b"AVC1");
            packet[4..12].copy_from_slice(&header[..8]);
            tokio::select! {
                _ = wait_cancelled(cancel) => return Ok(()),
                result = stream.read_exact(&mut packet[12..]) => result.map_err(error)?,
            };
            frames.send(Response::new(packet)).map_err(error)?;
            *sent_any = true;
        }
    }
    .await;

    let _ = child.start_kill();
    let _ = timeout(Duration::from_millis(800), child.wait()).await;
    forward_guard.cleanup().await;
    result
}

async fn screenrecord_video(
    app: &AppHandle,
    serial: &str,
    frames: &Channel<Response>,
    cancel: &mut watch::Receiver<bool>,
    stream_id: &str,
) -> Result<()> {
    let mut size = stream_size(serial).await;
    let mut attempts: Vec<(VideoTransport, bool)> = if size.is_some() {
        vec![
            (VideoTransport::ExecOut, true),
            (VideoTransport::ExecOut, false),
            (VideoTransport::ShellPty, true),
            (VideoTransport::ShellPty, false),
        ]
    } else {
        vec![
            (VideoTransport::ExecOut, false),
            (VideoTransport::ShellPty, false),
        ]
    };
    let mut attempt_idx = 0;
    let mut last_detail: Option<String> = None;

    loop {
        if *cancel.borrow() {
            return Ok(());
        }
        let (transport, use_size) = attempts[attempt_idx];
        let mut command = adb_checked()?;
        let subcommand = match transport {
            VideoTransport::ExecOut => "exec-out",
            VideoTransport::ShellPty => "shell",
        };
        command.args(["-s", serial, subcommand]);
        if transport == VideoTransport::ShellPty {
            command.arg("-T");
        }
        command.args(["screenrecord", "--output-format=h264", "--bit-rate", "4000000"]);
        if use_size && let Some(ref resolution) = size {
            command.args(["--size", resolution]);
        }
        command.args(["--time-limit", "180", "-"]);

        let mut child = process::spawn_captured(command)?;
        let mut video = child.stdout().take().ok_or("Android video output is unavailable.")?;
        let stderr = child.stderr().take().ok_or("Android video diagnostics are unavailable.")?;
        let started = Instant::now();

        let outcome = {
            let forward = async {
                let mut buffer = vec![0; 32 * 1024];
                let mut framer = AnnexBFramer::default();
                let mut sent_any = false;
                let mut first_read = true;
                loop {
                    enum ReadOutcome {
                        Bytes(usize),
                        IdleFlush,
                    }
                    let read_result = if framer.has_pending_slice() {
                        match timeout(Duration::from_millis(20), video.read(&mut buffer)).await {
                            Ok(res) => ReadOutcome::Bytes(res.map_err(error)?),
                            Err(_) => ReadOutcome::IdleFlush,
                        }
                    } else {
                        ReadOutcome::Bytes(video.read(&mut buffer).await.map_err(error)?)
                    };
                    match read_result {
                        ReadOutcome::IdleFlush => {
                            let packet = framer.flush();
                            if !packet.is_empty() {
                                frames.send(Response::new(packet)).map_err(error)?;
                                sent_any = true;
                            }
                        }
                        ReadOutcome::Bytes(0) => {
                            let packet = framer.flush();
                            if !packet.is_empty() {
                                frames.send(Response::new(packet)).map_err(error)?;
                                sent_any = true;
                            }
                            break;
                        }
                        ReadOutcome::Bytes(count) => {
                            if first_read {
                                let _ = app.emit("device-stream-ready", serde_json::json!({ "streamId": stream_id, "source": "screenrecord" }));
                            }
                            first_read = false;
                            let packet = framer.push(&buffer[..count])?;
                            if !packet.is_empty() {
                                frames.send(Response::new(packet)).map_err(error)?;
                                sent_any = true;
                            }
                        }
                    }
                }
                Ok::<_, String>(sent_any)
            };
            let read_diagnostics = async {
                let mut reader = BufReader::new(stderr);
                let mut line = Vec::new();
                let mut lines = Vec::new();
                while let Ok(count) = reader.read_until(b'\n', &mut line).await {
                    if count == 0 {
                        break;
                    }
                    let text = String::from_utf8_lossy(&line).trim().to_owned();
                    line.clear();
                    if !text.is_empty() {
                        let msg = format!("[screenrecord] {text}");
                        process::metro_message(app, "warn", &msg);
                        process::logcat_message(app, "warn", "Emulator", &msg);
                        lines.push(text);
                    }
                }
                Ok::<_, String>(lines.join("\n"))
            };
            let wait_child = async { child.wait().await.map_err(error) };
            let run_child = async { tokio::try_join!(forward, read_diagnostics, wait_child) };

            tokio::select! {
                biased;
                _ = wait_cancelled(cancel) => None,
                result = run_child => Some(result),
            }
        };

        let Some(result) = outcome else {
            let _ = child.start_kill();
            let _ = timeout(Duration::from_millis(800), child.wait()).await;
            return Ok(());
        };

        let (sent, detail, status) = match result {
            Ok(outcome) => outcome,
            Err(err) => {
                let _ = child.start_kill();
                let _ = timeout(Duration::from_millis(500), child.wait()).await;
                if *cancel.borrow() {
                    return Ok(());
                }
                return Err(err);
            }
        };
        if !detail.is_empty() {
            last_detail = Some(detail.clone());
        }

        if !sent && attempt_idx + 1 < attempts.len() {
            attempt_idx += 1;
            continue;
        }
        if status.success() && sent && started.elapsed() >= Duration::from_secs(1) {
            if use_size {
                size = stream_size(serial).await.or(size);
            }
            attempts = vec![(transport, use_size)];
            attempt_idx = 0;
            last_detail = None;
            continue;
        }
        let message = if !detail.is_empty() {
            detail
        } else if let Some(prev) = last_detail {
            prev
        } else {
            format!("Android video ended ({status}).")
        };
        return Err(message);
    }
}

async fn adb_video(
    app: &AppHandle,
    serial: &str,
    frames: &Channel<Response>,
    mut cancel: watch::Receiver<bool>,
    stream_id: &str,
) -> Result<()> {
    verify_device_online(serial).await?;
    ensure_device_booted_and_awake(serial).await?;

    let mut sent_any = false;
    match scrcpy_server_video(app, serial, frames, &mut cancel, &mut sent_any, stream_id).await {
        Ok(()) => return Ok(()),
        Err(scrcpy_err) => {
            if *cancel.borrow() {
                return Ok(());
            }
            if sent_any {
                return Err(scrcpy_err);
            }
            let notice = format!("scrcpy-server H.264 failed ({scrcpy_err}); falling back to screenrecord.");
            process::metro_message(app, "warn", &notice);
            process::logcat_message(app, "warn", "Emulator", &notice);
        }
    }

    screenrecord_video(app, serial, frames, &mut cancel, stream_id).await
}

#[tauri::command]
pub async fn start_device_stream(
    app: AppHandle,
    state: State<'_>,
    device_id: String,
    stream_id: String,
    frames: Channel<Response>,
    mode: Option<String>,
) -> Result<()> {
    if mode.as_deref().is_some_and(|mode| mode != "h264") {
        return Err("Unsupported device stream mode.".into());
    }
    let serial = device_serial(&state, &device_id).await?;
    let _op_guard = SCRCPY_OP_LOCK.lock().await;
    stop_scrcpy_dock_inner(&state, None).await?;
    let stale = {
        let mut guard = state.lock().await;
        guard.ensure_active()?;
        if guard.streams.contains_key(&stream_id) {
            return Err("This device stream already exists.".into());
        }
        std::mem::take(&mut guard.streams)
    };
    // NativeCore has a single device dock. Finish its prior capture before
    // opening another encoder, including during a rapid reconnect.
    for (_, session) in stale {
        finish_device_stream(session).await;
    }
    let mut guard = state.lock().await;
    guard.ensure_active()?;
    let (cancel_tx, cancel_rx) = watch::channel(false);
    let event_id = stream_id.clone();
    let task = tokio::spawn(async move {
        let result = adb_video(&app, &serial, &frames, cancel_rx, &event_id).await;
        if let Err(err) = result {
            process::metro_message(&app, "error", &err);
            process::logcat_message(&app, "error", "Emulator", &err);
            let _ = app.emit("device-stream-error", serde_json::json!({ "streamId": event_id, "message": err }));
        }
    });
    guard.streams.insert(stream_id, StreamSession { task, cancel: cancel_tx });
    Ok(())
}

#[tauri::command]
pub async fn stop_device_stream(state: State<'_>, stream_id: String) -> Result<()> {
    let _op_guard = SCRCPY_OP_LOCK.lock().await;
    if stream_id == "scrcpy" {
        return stop_scrcpy_dock_inner(&state, None).await;
    }
    let session = state.lock().await.streams.remove(&stream_id);
    if let Some(session) = session {
        finish_device_stream(session).await;
    }
    Ok(())
}

async fn finish_device_stream(session: StreamSession) {
    let _ = session.cancel.send(true);
    let mut task = session.task;
    if timeout(Duration::from_secs(6), &mut task).await.is_err() {
        task.abort();
        let _ = task.await;
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ScrcpyStatus {
    available: bool,
    version: Option<String>,
    path: Option<String>,
}

#[tauri::command]
pub async fn check_scrcpy() -> ScrcpyStatus {
    let (mut command, resolved) = scrcpy_command();
    command.arg("--version");
    match process::output(command).await {
        Ok(bytes) => {
            let text = String::from_utf8_lossy(&bytes);
            let first_line = text.lines().map(str::trim).find(|line| !line.is_empty()).unwrap_or("scrcpy");
            let version = first_line.split_whitespace()
                .find(|token| token.chars().next().is_some_and(|ch| ch.is_ascii_digit()))
                .map(str::to_owned)
                .or_else(|| Some(first_line.to_owned()));
            ScrcpyStatus {
                available: true,
                version,
                path: resolved.map(|path| path.to_string_lossy().into_owned()),
            }
        }
        Err(_) => ScrcpyStatus { available: false, version: None, path: None },
    }
}

#[cfg(windows)]
mod win32 {
    pub type Hwnd = isize;
    const SW_HIDE: i32 = 0;
    const SW_SHOWNA: i32 = 8;
    const SWP_NOSIZE: u32 = 0x0001;
    const SWP_NOMOVE: u32 = 0x0002;
    const SWP_NOZORDER: u32 = 0x0004;
    const SWP_NOACTIVATE: u32 = 0x0010;
    const SWP_FRAMECHANGED: u32 = 0x0020;
    const SWP_SHOWWINDOW: u32 = 0x0040;
    const GWLP_HWNDPARENT: i32 = -8;
    const GWL_EXSTYLE: i32 = -20;
    const WS_EX_TOOLWINDOW: isize = 0x0000_0080;
    const WS_EX_APPWINDOW: isize = 0x0004_0000;

    #[link(name = "user32")]
    unsafe extern "system" {
        fn EnumWindows(cb: unsafe extern "system" fn(Hwnd, isize) -> i32, lparam: isize) -> i32;
        fn GetWindowThreadProcessId(hwnd: Hwnd, lpdw_process_id: *mut u32) -> u32;
        fn IsWindow(hwnd: Hwnd) -> i32;
        fn IsWindowVisible(hwnd: Hwnd) -> i32;
        fn GetWindowTextW(hwnd: Hwnd, lp_string: *mut u16, n_max_count: i32) -> i32;
        fn SetWindowPos(hwnd: Hwnd, insert_after: Hwnd, x: i32, y: i32, cx: i32, cy: i32, flags: u32) -> i32;
        fn ShowWindow(hwnd: Hwnd, cmd_show: i32) -> i32;
        fn GetWindowLongPtrW(hwnd: Hwnd, n_index: i32) -> isize;
        fn SetWindowLongPtrW(hwnd: Hwnd, n_index: i32, dw_new_long: isize) -> isize;
    }

    struct FindContext<'a> {
        pid: u32,
        title: &'a str,
        found: Option<Hwnd>,
    }

    unsafe extern "system" fn enum_callback(hwnd: Hwnd, lparam: isize) -> i32 {
        let ctx = unsafe { &mut *(lparam as *mut FindContext<'_>) };
        let mut window_pid = 0u32;
        unsafe { GetWindowThreadProcessId(hwnd, &mut window_pid) };
        if window_pid != ctx.pid || unsafe { IsWindowVisible(hwnd) } == 0 {
            return 1;
        }
        let mut buf = [0u16; 256];
        let len = unsafe { GetWindowTextW(hwnd, buf.as_mut_ptr(), buf.len() as i32) };
        if len > 0 {
            let title = String::from_utf16_lossy(&buf[..len as usize]);
            if title.contains(ctx.title) {
                ctx.found = Some(hwnd);
                return 0;
            }
        }
        1
    }

    pub fn find_window_for_pid(pid: u32, title: &str) -> Option<Hwnd> {
        let mut ctx = FindContext { pid, title, found: None };
        let ptr = (&mut ctx as *mut FindContext<'_>) as isize;
        unsafe { EnumWindows(enum_callback, ptr) };
        ctx.found
    }

    pub fn attach_owner(hwnd: Hwnd, owner_hwnd: Option<Hwnd>) {
        unsafe {
            if IsWindow(hwnd) == 0 {
                return;
            }
            if let Some(owner) = owner_hwnd && owner != 0 {
                SetWindowLongPtrW(hwnd, GWLP_HWNDPARENT, owner);
            }
            let ex_style = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
            let next_style = (ex_style | WS_EX_TOOLWINDOW) & !WS_EX_APPWINDOW;
            if next_style != ex_style {
                SetWindowLongPtrW(hwnd, GWL_EXSTYLE, next_style);
                SetWindowPos(hwnd, 0, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
            }
        }
    }

    pub fn set_bounds(hwnd: Hwnd, x: i32, y: i32, width: i32, height: i32, visible: bool) {
        unsafe {
            if IsWindow(hwnd) == 0 {
                return;
            }
            if visible && width > 1 && height > 1 {
                SetWindowPos(hwnd, 0, x, y, width, height, SWP_NOZORDER | SWP_NOACTIVATE | SWP_SHOWWINDOW);
                ShowWindow(hwnd, SW_SHOWNA);
            } else {
                ShowWindow(hwnd, SW_HIDE);
            }
        }
    }
}

fn resolve_screen_bounds(app: &AppHandle, bounds: ScrcpyBounds) -> Option<(i32, i32, i32, i32)> {
    let window = app.get_webview_window("main")
        .or_else(|| app.webview_windows().into_values().next())?;
    let origin = window.inner_position().ok()?;
    let scale = window.scale_factor().ok().filter(|s| *s > 0.0).unwrap_or(1.0);
    let x = origin.x + (bounds.x * scale).round() as i32;
    let y = origin.y + (bounds.y * scale).round() as i32;
    let width = (bounds.width * scale).round().max(1.0) as i32;
    let height = (bounds.height * scale).round().max(1.0) as i32;
    Some((x, y, width, height))
}

#[cfg(windows)]
pub fn apply_scrcpy_bounds(app: &AppHandle, hwnd: isize, bounds: ScrcpyBounds) {
    if let Some((x, y, width, height)) = resolve_screen_bounds(app, bounds) {
        win32::set_bounds(hwnd, x, y, width, height, bounds.visible);
    }
}

#[cfg(not(windows))]
pub fn apply_scrcpy_bounds(_app: &AppHandle, _hwnd: isize, _bounds: ScrcpyBounds) {}

pub fn reposition_scrcpy_on_window_move(app: &AppHandle) {
    let state = app.state::<SharedState>();
    if let Ok(guard) = state.try_lock()
        && let Some(dock) = guard.scrcpy.as_ref()
        && let Some(hwnd) = dock.hwnd
    {
        let bounds = dock.bounds;
        drop(guard);
        apply_scrcpy_bounds(app, hwnd, bounds);
    }
}

async fn stop_scrcpy_dock_inner(state: &State<'_>, expected_session: Option<&str>) -> Result<()> {
    let mut child = {
        let mut guard = state.lock().await;
        if let Some(session_id) = expected_session
            && !guard.scrcpy.as_ref().is_some_and(|dock| dock.session_id.as_deref() == Some(session_id))
        {
            return Ok(());
        }
        guard.scrcpy = None;
        guard.children.remove("scrcpy")
    };
    if let Some(ref mut child) = child {
        let _ = child.start_kill();
        let _ = timeout(Duration::from_secs(2), child.wait()).await;
    }
    Ok(())
}

#[tauri::command]
pub async fn start_scrcpy_dock(
    app: AppHandle,
    state: State<'_>,
    device_id: String,
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    visible: Option<bool>,
    session_id: Option<String>,
) -> Result<()> {
    let _op_guard = SCRCPY_OP_LOCK.lock().await;
    let serial = device_serial(&state, &device_id).await?;
    stop_scrcpy_dock_inner(&state, None).await?;
    let stale_streams = {
        let mut guard = state.lock().await;
        guard.ensure_active()?;
        std::mem::take(&mut guard.streams)
    };
    for (_, session) in stale_streams {
        finish_device_stream(session).await;
    }

    let bounds = ScrcpyBounds { x, y, width, height, visible: visible.unwrap_or(true) };
    let screen_bounds = resolve_screen_bounds(&app, bounds);
    let title = format!("NativeCore-scrcpy-{serial}");
    let (mut command, _) = scrcpy_command();
    command.args([
        "-s", &serial,
        "--window-borderless",
        "--max-fps", if serial.starts_with("emulator-") { "65" } else { "60" },
        "--video-bit-rate", "8M",
        "--no-audio",
        "--stay-awake",
        "--window-title", &title,
    ]);
    if serial.starts_with("emulator-") {
        // The compact dock gains little from encoding the full 1080 × 2424
        // framebuffer in the guest. Leave physical devices at native size.
        command.args(["--max-size", "1280"]);
    }
    if let Some((sx, sy, sw, sh)) = screen_bounds {
        command.args([
            "--window-x", &sx.to_string(),
            "--window-y", &sy.to_string(),
            "--window-width", &sw.max(120).to_string(),
            "--window-height", &sh.max(120).to_string(),
        ]);
    }

    let mut child = process::spawn_captured(command)?;
    let pid = child.id().ok_or("scrcpy exited before startup.")?;
    let last_error = Arc::new(Mutex::new(None::<String>));
    let mut readers = Vec::new();
    let observe = |last_error: Arc<Mutex<Option<String>>>| move |line: &str| {
        if !line.trim().is_empty() && let Ok(mut err) = last_error.lock() {
            *err = Some(line.to_owned());
        }
    };
    if let Some(stdout) = child.stdout().take() {
        readers.push(process::pipe_observed(app.clone(), stdout, LogKind::Emulator, false, observe(last_error.clone())));
    }
    if let Some(stderr) = child.stderr().take() {
        readers.push(process::pipe_observed(app.clone(), stderr, LogKind::Emulator, true, observe(last_error.clone())));
    }

    {
        let mut guard = state.lock().await;
        if let Err(err) = guard.ensure_active() {
            drop(guard);
            let _ = child.start_kill();
            return Err(err);
        }
        guard.children.insert("scrcpy".into(), child);
        guard.scrcpy = Some(ScrcpyDock {
            pid,
            session_id,
            bounds,
            hwnd: None,
        });
    }

    tokio::spawn(async move {
        let mut attached_hwnd = None::<isize>;
        let attach_deadline = Instant::now() + Duration::from_secs(5);
        loop {
            #[cfg(windows)]
            if attached_hwnd.is_none() && Instant::now() < attach_deadline {
                if let Some(hwnd) = win32::find_window_for_pid(pid, &title) {
                    let owner = app.get_webview_window("main")
                        .or_else(|| app.webview_windows().into_values().next())
                        .and_then(|win| win.hwnd().ok())
                        .map(|h| h.0 as isize);
                    win32::attach_owner(hwnd, owner);
                    let current_bounds = {
                        let shared = app.state::<SharedState>();
                        let mut guard = shared.lock().await;
                        if let Some(dock) = guard.scrcpy.as_mut().filter(|dock| dock.pid == pid) {
                            dock.hwnd = Some(hwnd);
                            Some(dock.bounds)
                        } else {
                            None
                        }
                    };
                    if let Some(current_bounds) = current_bounds {
                        apply_scrcpy_bounds(&app, hwnd, current_bounds);
                    }
                    attached_hwnd = Some(hwnd);
                }
            }
            #[cfg(not(windows))]
            let _ = (&attach_deadline, &mut attached_hwnd, &title);

            let exited = {
                let shared = app.state::<SharedState>();
                let mut guard = shared.lock().await;
                let Some(child) = guard.children.get_mut("scrcpy") else { return; };
                if child.id() != Some(pid) {
                    return;
                }
                match child.try_wait() {
                    Ok(Some(status)) => {
                        if let Some(mut removed) = guard.children.remove("scrcpy") {
                            let _ = removed.start_kill();
                        }
                        let expected_active = guard.scrcpy.as_ref().is_some_and(|dock| dock.pid == pid);
                        if expected_active {
                            guard.scrcpy = None;
                        }
                        Some((status, expected_active))
                    }
                    Ok(None) => None,
                    Err(_) => return,
                }
            };

            if let Some((status, emit_exit)) = exited {
                if emit_exit {
                    let _ = timeout(Duration::from_millis(300), async {
                        for reader in readers { let _ = reader.await; }
                    }).await;
                    let message = last_error.lock().ok().and_then(|err| err.clone())
                        .unwrap_or_else(|| format!("scrcpy exited ({status})."));
                    let _ = app.emit("scrcpy-exited", serde_json::json!({
                        "deviceId": device_id,
                        "message": message,
                    }));
                }
                return;
            }
            sleep(Duration::from_millis(if attached_hwnd.is_some() { 250 } else { 30 })).await;
        }
    });

    Ok(())
}

#[tauri::command]
pub async fn sync_scrcpy_bounds(
    app: AppHandle,
    state: State<'_>,
    x: f64,
    y: f64,
    width: f64,
    height: f64,
    visible: Option<bool>,
) -> Result<()> {
    let bounds = ScrcpyBounds { x, y, width, height, visible: visible.unwrap_or(true) };
    let hwnd = {
        let mut guard = state.lock().await;
        let Some(dock) = guard.scrcpy.as_mut() else { return Ok(()); };
        dock.bounds = bounds;
        dock.hwnd
    };
    if let Some(hwnd) = hwnd {
        apply_scrcpy_bounds(&app, hwnd, bounds);
    }
    Ok(())
}

#[tauri::command]
pub async fn stop_scrcpy_dock(state: State<'_>, session_id: Option<String>) -> Result<()> {
    let _op_guard = SCRCPY_OP_LOCK.lock().await;
    stop_scrcpy_dock_inner(&state, session_id.as_deref()).await
}

#[tauri::command]
pub fn log_emulator_diagnostic(app: AppHandle, level: String, message: String) {
    let trimmed = message.trim();
    if trimmed.is_empty() {
        return;
    }
    let normalized = match level.as_str() {
        "error" | "warn" | "info" | "js" => level.as_str(),
        _ => "info",
    };
    process::logcat_message(&app, normalized, "Emulator", trimmed);
}

#[tauri::command]
pub async fn send_touch(
    state: State<'_>, device_id: String, x: f64, y: f64, landscape: bool,
    end: Option<[f64; 2]>, duration_ms: Option<u32>,
) -> Result<()> {
    if !(0.0..=1.0).contains(&x) || !(0.0..=1.0).contains(&y) {
        return Err("Touch coordinates must be inside the screen.".into());
    }
    if end.is_some_and(|end| end.iter().any(|value| !(0.0..=1.0).contains(value))) {
        return Err("Touch coordinates must be inside the screen.".into());
    }
    let serial = device_serial(&state, &device_id).await?;
    let display = adb_output(&serial, &["shell", "wm", "size"]).await?;
    let (mut width, mut height) = parse_display_dimensions(&String::from_utf8_lossy(&display))
        .ok_or("Android display dimensions are unavailable.")?;
    if (width > height) != landscape {
        std::mem::swap(&mut width, &mut height);
    }
    let coordinate = |value: f64, dimension: u32| ((dimension - 1) as f64 * value).round().to_string();
    let x = coordinate(x, width);
    let y = coordinate(y, height);
    if let Some([end_x, end_y]) = end {
        let end_x = coordinate(end_x, width);
        let end_y = coordinate(end_y, height);
        let duration = duration_ms.unwrap_or(300).clamp(80, 1500).to_string();
        adb_output(&serial, &["shell", "input", "swipe", &x, &y, &end_x, &end_y, &duration]).await?;
    } else {
        adb_output(&serial, &["shell", "input", "tap", &x, &y]).await?;
    }
    Ok(())
}

pub async fn reload(serial: &str) -> Result<()> {
    adb_output(serial, &["shell", "input", "keyevent", "46", "46"]).await?;
    Ok(())
}

#[tauri::command]
pub async fn send_key(state: State<'_>, device_id: String, key: String) -> Result<()> {
    let serial = device_serial(&state, &device_id).await?;
    let code = match key.as_str() {
        "power" => "26",
        "vol_up" => "24",
        "vol_down" => "25",
        "back" => "4",
        "home" => "3",
        "dev_menu" => "82",
        "reload_js" => return reload(&serial).await,
        _ => return Err("Unknown device key.".into()),
    };
    adb_output(&serial, &["shell", "input", "keyevent", code]).await?;
    Ok(())
}

#[tauri::command]
pub async fn rotate_device(state: State<'_>, device_id: String) -> Result<()> {
    let serial = device_serial(&state, &device_id).await?;
    let rotation = adb_output(&serial, &["shell", "settings", "get", "system", "user_rotation"]).await?;
    let next = if matches!(String::from_utf8_lossy(&rotation).trim(), "1" | "3") { "0" } else { "1" };
    adb_output(&serial, &["shell", "wm", "user-rotation", "lock", next]).await?;
    Ok(())
}

#[tauri::command]
pub async fn take_screenshot(app: AppHandle, state: State<'_>, device_id: String) -> Result<Option<PathBuf>> {
    let serial = device_serial(&state, &device_id).await?;
    let png = capture(&serial).await?;
    let (send, receive) = tokio::sync::oneshot::channel();
    app.dialog().file().set_title("Save Android Screenshot").set_file_name("android-screenshot.png")
        .add_filter("PNG image", &["png"]).save_file(move |file| { let _ = send.send(file); });
    let Some(file) = receive.await.map_err(error)? else { return Ok(None) };
    let path = file.into_path().map_err(error)?;
    tokio::fs::write(&path, png).await.map_err(error)?;
    Ok(Some(path))
}

#[cfg(test)]
mod tests {
    use super::{
        AnnexBFramer, BootDiagnostics, parse_display_dimensions,
        parse_getprop_gpu_mode, target_stream_size,
    };
    use std::time::Duration;

    #[cfg(windows)]
    fn exit_status(code: u32) -> std::process::ExitStatus {
        use std::os::windows::process::ExitStatusExt;
        std::process::ExitStatus::from_raw(code)
    }

    #[cfg(unix)]
    fn exit_status(code: i32) -> std::process::ExitStatus {
        use std::os::unix::process::ExitStatusExt;
        std::process::ExitStatus::from_raw(code << 8)
    }

    #[test]
    fn boot_diagnostics_catches_gl_angle_vulkan_qt_driver_failures() {
        for line in [
            "qt.qpa.gl: Unable to find a suitable GL context",
            "ERROR | Vulkan driver failed during vkCreateInstance",
            "FATAL | ANGLE D3D11 backend initialization failed",
            "WARNING | libGL error: failed to load driver: swrast",
        ] {
            let mut diag = BootDiagnostics::default();
            diag.observe(line);
            assert!(diag.should_retry_auto(exit_status(1), Duration::from_secs(2)), "expected retry for: {line}");
        }

        let mut multiline = BootDiagnostics::default();
        multiline.observe("INFO | Initializing OpenGL renderer");
        multiline.observe("FATAL | Process aborted");
        assert!(multiline.should_retry_auto(exit_status(1), Duration::from_secs(3)));

        let mut non_gpu = BootDiagnostics::default();
        non_gpu.observe("ERROR | Another emulator instance is already running");
        assert!(!non_gpu.should_retry_auto(exit_status(1), Duration::from_secs(2)));

        let mut fast_crash = BootDiagnostics::default();
        fast_crash.observe("EXIT | sudden crash code -1073741819");
        assert!(fast_crash.should_retry_auto(exit_status(1), Duration::from_secs(3)));
    }

    #[test]
    fn getprop_gpu_mode_parses_gles_and_egl() {
        assert_eq!(parse_getprop_gpu_mode("[ro.kernel.qemu.gles]: [1]\n[ro.hardware.egl]: [emulation]\n"), Some("host"));
        assert_eq!(parse_getprop_gpu_mode("[qemu.gles]: [1]\n"), Some("host"));
        assert_eq!(parse_getprop_gpu_mode("[ro.kernel.qemu.gles]: [0]\n[ro.kernel.qemu]: [1]\n"), Some("auto"));
        assert_eq!(parse_getprop_gpu_mode("[ro.kernel.qemu.gles]: [1]\n[ro.hardware.egl]: [swiftshader]\n"), Some("auto"));
    }

    #[test]
    fn stream_size_scales_portrait_and_landscape() {
        let dims = parse_display_dimensions("Physical size: 1080x2340\nOverride size: 1080x2340\n").unwrap();
        assert_eq!(dims, (1080, 2340));
        assert_eq!(target_stream_size(1080, 2340), "720x1560");
        assert_eq!(target_stream_size(2340, 1080), "1560x720");
        assert_eq!(target_stream_size(1080, 2400), "720x1600");
        assert_eq!(target_stream_size(720, 1280), "720x1280");
    }

    #[test]
    fn annex_b_framer_normalizes_start_codes_and_prepends_sps_pps_to_idr() {
        let mut framer = AnnexBFramer::default();
        // Bare SPS + PPS does not emit orphaned parameter chunks without a slice
        let chunk1 = [
            0x00, 0x00, 0x01, 0x67, 0x42, 0xE0, 0x1E, // SPS
            0x00, 0x00, 0x01, 0x68, 0xCE, 0x3C,       // PPS
        ];
        assert!(framer.push(&chunk1).unwrap().is_empty());
        assert!(!framer.has_pending_slice());

        // Trailing IDR slice triggers pending slice flush with cached SPS + PPS prepended
        let out2 = framer.push(&[0x00, 0x00, 0x01, 0x65, 0x88, 0x99, 0xAA]).unwrap();
        assert!(out2.is_empty());
        assert!(framer.has_pending_slice());
        let flushed = framer.flush();
        assert_eq!(
            flushed,
            vec![
                0x00, 0x00, 0x00, 0x01, 0x67, 0x42, 0xE0, 0x1E,
                0x00, 0x00, 0x00, 0x01, 0x68, 0xCE, 0x3C,
                0x00, 0x00, 0x00, 0x01, 0x65, 0x88, 0x99, 0xAA,
            ]
        );
        assert!(!framer.has_pending_slice());
    }
}
