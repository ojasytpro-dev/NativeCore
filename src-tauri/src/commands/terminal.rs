use super::fs::{project_paths_equal, strip_win_prefix};
use crate::state::{Result, SharedState, State, blocking, error};
use portable_pty::{Child, CommandBuilder, MasterPty, PtySize, native_pty_system};
use serde::Serialize;
use std::{
    io::{Read, Write},
    path::{Path, PathBuf},
    sync::{Arc, Mutex},
    time::Duration,
};
use tauri::{AppHandle, Emitter, Manager};

pub struct TerminalSession {
    id: String,
    child: Mutex<Box<dyn Child + Send + Sync>>,
    master: Mutex<Box<dyn MasterPty + Send>>,
    writer: Mutex<Box<dyn Write + Send>>,
}

impl TerminalSession {
    pub fn terminate(&self) -> Result<()> {
        let mut child = self.child.lock().map_err(error)?;
        if child.try_wait().map_err(error)?.is_none() {
            child.kill().map_err(error)?;
            child.wait().map_err(error)?;
        }
        Ok(())
    }
}

impl Drop for TerminalSession {
    fn drop(&mut self) {
        let _ = self.terminate();
    }
}

fn dimensions(cols: u16, rows: u16) -> Result<PtySize> {
    if !(1..=1000).contains(&cols) || !(1..=1000).contains(&rows) {
        return Err("Invalid terminal dimensions.".into());
    }
    Ok(PtySize { cols, rows, ..PtySize::default() })
}

fn open_shell(id: String, cwd: PathBuf, size: PtySize, prefer_cmd: bool) -> Result<(TerminalSession, Box<dyn Read + Send>)> {
    let pair = native_pty_system().openpty(size).map_err(error)?;
    let reader = pair.master.try_clone_reader().map_err(error)?;
    let writer = pair.master.take_writer().map_err(error)?;
    let command = |program: &Path, args: &[&str]| {
        let mut shell = CommandBuilder::new(program.as_os_str());
        shell.args(args);
        shell.cwd(&cwd);
        shell.env("TERM", "xterm-256color");
        shell
    };
    #[cfg(windows)]
    let child = {
        let system = std::env::var_os("SystemRoot").map(PathBuf::from);
        let powershell = system.as_ref().map_or_else(|| PathBuf::from("powershell.exe"), |root| {
            root.join("System32").join("WindowsPowerShell").join("v1.0").join("powershell.exe")
        });
        let cmd = system.as_ref().map_or_else(|| PathBuf::from("cmd.exe"), |root| root.join("System32").join("cmd.exe"));
        if prefer_cmd {
            pair.slave.spawn_command(command(&cmd, &[])).map_err(error)?
        } else {
            pair.slave.spawn_command(command(&powershell, &["-NoLogo"])).or_else(|powershell_error| {
            pair.slave.spawn_command(command(&cmd, &[]))
                .map_err(|cmd_error| format!("Could not start PowerShell ({powershell_error}) or cmd.exe ({cmd_error})."))
            })?
        }
    };
    #[cfg(not(windows))]
    let child = {
        let _ = prefer_cmd;
        let shell = std::env::var_os("SHELL").map_or_else(|| PathBuf::from("/bin/sh"), PathBuf::from);
        pair.slave.spawn_command(command(&shell, &[])).map_err(error)?
    };
    Ok((TerminalSession {
        id,
        child: Mutex::new(child),
        master: Mutex::new(pair.master),
        writer: Mutex::new(writer),
    }, reader))
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct TerminalOutput<'a> {
    session_id: &'a str,
    data: &'a [u8],
}

#[tauri::command]
pub async fn spawn_terminal(app: AppHandle, state: State<'_>, cwd: String, cols: u16, rows: u16, session_id: String, shell: Option<String>) -> Result<()> {
    let prefer_cmd = match shell.as_deref().unwrap_or("powershell") {
        "cmd" => true,
        "powershell" => false,
        _ => return Err("Unsupported terminal shell.".into()),
    };
    let size = dimensions(cols, rows)?;
    let mut guard = state.lock().await;
    guard.ensure_active()?;
    if guard.terminal.is_some() {
        return Err("A terminal session is already running.".into());
    }
    let root = guard.project.as_deref();
    let cwd = if let Some(root) = root {
        let clean = PathBuf::from(strip_win_prefix(&root.to_string_lossy()));
        if !project_paths_equal(Path::new(&cwd), root) {
            return Err("The requested folder is no longer the active project.".into());
        }
        clean
    } else if cwd.is_empty() {
        app.path().home_dir().map_err(error)?
    } else {
        return Err("Open a project folder first.".into());
    };
    let id = session_id.clone();
    let (terminal, mut reader) = blocking(move || open_shell(id, cwd, size, prefer_cmd)).await?;
    guard.terminal = Some(Arc::new(terminal));
    let monitor_app = app.clone();
    let monitored_id = session_id.clone();
    tauri::async_runtime::spawn(async move {
        let state = monitor_app.state::<SharedState>();
        loop {
            tokio::time::sleep(Duration::from_millis(200)).await;
            let mut guard = state.lock().await;
            let Some(terminal) = guard.terminal.as_ref().filter(|terminal| terminal.id == monitored_id) else { break };
            let exited = terminal.child.lock().ok()
                .and_then(|mut child| child.try_wait().ok().flatten()).is_some();
            if exited {
                let terminal = guard.terminal.take();
                drop(guard);
                // ConPTY may keep its output pipe open until the master is dropped.
                let _ = blocking(move || { drop(terminal); Ok(()) }).await;
                break;
            }
        }
    });
    std::thread::spawn(move || {
        let mut bytes = [0; 8192];
        loop {
            match reader.read(&mut bytes) {
                Ok(0) => break,
                Ok(count) => {
                    if app.emit("terminal:data", TerminalOutput { session_id: &session_id, data: &bytes[..count] }).is_err() {
                        break;
                    }
                }
                Err(err) if err.kind() == std::io::ErrorKind::Interrupted => continue,
                Err(_) => break,
            }
        }
        drop(reader);
        let shared = app.state::<SharedState>();
        let terminal = {
            let mut guard = shared.blocking_lock();
            if guard.terminal.as_ref().is_some_and(|active| active.id == session_id) {
                guard.terminal.take()
            } else {
                None
            }
        };
        drop(terminal);
        let _ = app.emit("terminal:exit", session_id);
    });
    Ok(())
}

async fn active_session(state: &State<'_>, id: &str) -> Result<Arc<TerminalSession>> {
    state.lock().await.terminal.as_ref()
        .filter(|terminal| terminal.id == id).cloned()
        .ok_or_else(|| "The terminal session has ended.".into())
}

#[tauri::command]
pub async fn write_terminal(state: State<'_>, session_id: String, data: String) -> Result<()> {
    let terminal = active_session(&state, &session_id).await?;
    blocking(move || terminal.writer.lock().map_err(error)?.write_all(data.as_bytes()).map_err(error)).await
}

#[tauri::command]
pub async fn resize_terminal(state: State<'_>, session_id: String, cols: u16, rows: u16) -> Result<()> {
    let size = dimensions(cols, rows)?;
    let terminal = active_session(&state, &session_id).await?;
    blocking(move || terminal.master.lock().map_err(error)?.resize(size).map_err(error)).await
}

#[tauri::command]
pub async fn kill_terminal(state: State<'_>, session_id: String) -> Result<()> {
    let mut guard = state.lock().await;
    if guard.terminal.as_ref().is_some_and(|terminal| terminal.id == session_id) {
        let terminal = guard.terminal.as_ref().unwrap().clone();
        blocking(move || terminal.terminate()).await?;
        guard.terminal = None;
    }
    Ok(())
}
