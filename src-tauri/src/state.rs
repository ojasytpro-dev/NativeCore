use crate::commands::{lsp::TsLsp, process::ManagedChild, terminal::TerminalSession};
use notify::RecommendedWatcher;
use std::{collections::HashMap, path::PathBuf, sync::Arc};
use tokio::{sync::{Mutex, watch}, task::JoinHandle};

pub type SharedState = Arc<Mutex<AppState>>;
pub type State<'a> = tauri::State<'a, SharedState>;
pub type Result<T> = std::result::Result<T, String>;

#[derive(Default)]
pub struct AppState {
    pub project: Option<PathBuf>,
    pub watcher: Option<RecommendedWatcher>,
    pub children: HashMap<String, ManagedChild>,
    pub terminal: Option<Arc<TerminalSession>>,
    pub ts_lsp: Option<TsLsp>,
    pub emulators: HashMap<String, Emulator>,
    pub streams: HashMap<String, StreamSession>,
    pub scrcpy: Option<ScrcpyDock>,
    pub metro_target: Option<String>,
    pub metro_server: Option<(u16, bool, bool)>, // port, Expo, web enabled
    pub logcat_target: Option<String>,
    pub exiting: bool,
}

pub struct Emulator {
    pub serial: String,
    pub gpu_mode: &'static str,
    pub pid: u32,
    pub ready: bool,
}

pub struct StreamSession {
    pub task: JoinHandle<()>,
    pub cancel: watch::Sender<bool>,
}

#[derive(Clone, Copy)]
pub struct ScrcpyBounds {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
    pub visible: bool,
}

pub struct ScrcpyDock {
    pub pid: u32,
    pub session_id: Option<String>,
    pub bounds: ScrcpyBounds,
    pub hwnd: Option<isize>,
}

impl AppState {
    pub fn ensure_active(&self) -> Result<()> {
        if self.exiting {
            return Err("NativeCore is shutting down.".into());
        }
        Ok(())
    }
}

pub async fn blocking<T: Send + 'static>(
    operation: impl FnOnce() -> Result<T> + Send + 'static,
) -> Result<T> {
    tokio::task::spawn_blocking(operation).await.map_err(error)?
}

pub fn error(error: impl std::fmt::Display) -> String {
    error.to_string()
}
