use super::{emulator, fs, process};
use crate::state::{Result, State, blocking, error};
use serde::Serialize;
use std::{path::{Path, PathBuf}, time::Duration};
use tauri::ipc::Channel;
use tokio::{io::{AsyncBufReadExt, AsyncRead, BufReader}, process::Command, time::timeout};

mod nativewind;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectPulse {
    path: String,
    git_branch: Option<String>,
    dirty: Option<bool>,
    file_statuses: Option<std::collections::BTreeMap<String, &'static str>>,
    framework_version: Option<String>,
}

async fn inspect_project(path: String, include_files: bool) -> ProjectPulse {
    let root = PathBuf::from(fs::strip_win_prefix(&path));
    let mut pulse = ProjectPulse { path, git_branch: None, dirty: None, file_statuses: None, framework_version: None };
    if !root.is_absolute() {
        return pulse;
    }
    let Ok(root) = tokio::fs::canonicalize(root).await else { return pulse };
    let mut git = process::command("git");
    git.current_dir(fs::strip_win_prefix(&root.to_string_lossy()))
        .args(["--no-optional-locks", "-c", "core.fsmonitor=false", "status", "--porcelain=v1", "--branch", "-z", "--no-renames"])
        .arg(if include_files { "--untracked-files=all" } else { "--untracked-files=normal" });
    let (manifest, git_status) = tokio::join!(fs::package(&root), process::output(git));
    if let Ok(output) = git_status {
        let output = String::from_utf8_lossy(&output);
        let mut lines = output.split('\0');
        if let Some(branch) = lines.next().and_then(|line| line.strip_prefix("## ")) {
            let branch = branch.strip_prefix("No commits yet on ").or_else(|| branch.strip_prefix("Initial commit on ")).unwrap_or(branch);
            pulse.git_branch = Some(if branch.starts_with("HEAD (") { "Detached HEAD".into() }
                else { branch.split("...").next().unwrap_or(branch).to_owned() });
            let mut lines = lines.filter(|line| !line.is_empty()).peekable();
            pulse.dirty = Some(lines.peek().is_some());
            if include_files {
                pulse.file_statuses = Some(lines.filter_map(|line| {
                    let (status, path) = line.split_at_checked(3)?;
                    Some((path.to_owned(), if status == "?? " { "untracked" } else { "modified" }))
                }).collect());
            }
        }
    }
    if let Ok(manifest) = manifest {
        let package = if fs::is_expo(&manifest) { "expo" } else { "react-native" };
        let declared = manifest["dependencies"][package].as_str()
            .or_else(|| manifest["devDependencies"][package].as_str()).map(str::to_owned);
        let installed = match tokio::fs::canonicalize(root.join("node_modules").join(package)).await {
            Ok(installed) if installed.starts_with(&root) => fs::package(&installed).await.ok()
                .and_then(|manifest| manifest["version"].as_str().map(str::to_owned)),
            _ => None,
        };
        pulse.framework_version = installed.or(declared);
    }
    pulse
}

#[tauri::command]
pub async fn launcher_project_pulse(paths: Vec<String>, include_files: Option<bool>) -> Result<Vec<ProjectPulse>> {
    let mut tasks = tokio::task::JoinSet::new();
    for path in paths.into_iter().take(13) {
        tasks.spawn(inspect_project(path, include_files.unwrap_or(false)));
    }
    let mut projects = Vec::new();
    while let Some(project) = tasks.join_next().await {
        projects.push(project.map_err(error)?);
    }
    Ok(projects)
}

#[cfg(test)]
mod pulse_tests {
    use super::*;

    #[tokio::test]
    async fn detects_unborn_branch_dirty_tree_and_installed_expo() {
        let folder = tempfile::tempdir().unwrap();
        let mut git = process::command("git");
        git.current_dir(folder.path()).args(["init", "--initial-branch", "nativecore-test"]);
        process::output(git).await.unwrap();
        tokio::fs::write(folder.path().join("package.json"), r#"{"dependencies":{"expo":"^58.0.0"}}"#).await.unwrap();
        let expo = folder.path().join("node_modules/expo");
        tokio::fs::create_dir_all(&expo).await.unwrap();
        tokio::fs::write(expo.join("package.json"), r#"{"version":"58.0.9"}"#).await.unwrap();
        let result = inspect_project(folder.path().to_string_lossy().into_owned(), true).await;
        assert_eq!(result.git_branch.as_deref(), Some("nativecore-test"));
        assert_eq!(result.dirty, Some(true));
        assert_eq!(result.framework_version.as_deref(), Some("58.0.9"));
    }
}

#[derive(Serialize)]
pub struct ToolStatus {
    ready: bool,
    detail: String,
}

async fn check_tool(mut command: Command, missing: &str) -> ToolStatus {
    command.arg("--version");
    match process::output(command).await {
        Ok(bytes) => {
            let version = String::from_utf8_lossy(&bytes);
            ToolStatus { ready: true, detail: version.lines().next().unwrap_or("Available").trim().to_owned() }
        }
        Err(_) => ToolStatus { ready: false, detail: missing.to_owned() },
    }
}

#[derive(Serialize)]
pub struct LauncherEnvironment {
    node: ToolStatus,
    expo: ToolStatus,
    android: ToolStatus,
}

#[tauri::command]
pub async fn launcher_environment(state: State<'_>) -> Result<LauncherEnvironment> {
    let project = state.lock().await.project.clone();
    let expo = async {
        if let Some(root) = project {
            let binary = if cfg!(windows) { "expo.cmd" } else { "expo" };
            let modules = root.join("node_modules");
            if modules.join(".bin").join(binary).is_file() {
                let version = tokio::fs::read(modules.join("@expo").join("cli").join("package.json")).await.ok()
                    .and_then(|bytes| serde_json::from_slice::<serde_json::Value>(&bytes).ok())
                    .and_then(|manifest| manifest["version"].as_str().map(str::to_owned));
                return ToolStatus { ready: true, detail: version.map_or_else(|| "Available in workspace".into(), |version| format!("{version} · workspace")) };
            }
        }
        let expo_binary = if cfg!(windows) { "expo.cmd" } else { "expo" };
        check_tool(process::command(expo_binary), "Available after installing an Expo project's dependencies").await
    };
    let (node, expo, android) = tokio::join!(
        check_tool(process::command("node"), "Node.js was not found on PATH"),
        expo,
        check_tool(emulator::adb(), "Android Platform-Tools were not found"),
    );
    Ok(LauncherEnvironment { node, expo, android })
}

struct SetupDirectory {
    staging: tempfile::TempDir,
    source: PathBuf,
    destination: PathBuf,
}

async fn prepare_project(parent: String, name: &str) -> Result<SetupDirectory> {
    let parent = tokio::fs::canonicalize(PathBuf::from(fs::strip_win_prefix(&parent))).await.map_err(error)?;
    if !parent.is_dir() { return Err("Choose an existing parent folder.".into()); }
    let name = fs::entry_name(name)?.to_owned();
    let destination = parent.join(&name);
    if destination.symlink_metadata().is_ok() {
        return Err("A file or folder with that name already exists.".into());
    }
    let staging = blocking(move || tempfile::Builder::new().prefix(".nativecore-").tempdir_in(parent).map_err(error)).await?;
    Ok(SetupDirectory { source: staging.path().join(name), staging, destination })
}

impl SetupDirectory {
    async fn finish(self) -> Result<String> {
        if !self.source.is_dir() {
            return Err("The setup command did not produce a project folder.".into());
        }
        blocking(move || {
            let Self { staging, source, destination } = self;
            fs::rename_without_replace(&source, &destination)?;
            drop(staging);
            Ok(fs::strip_win_prefix(&destination.to_string_lossy()))
        }).await
    }
}

fn log_progress(progress: Option<&Channel<String>>, line: &str) {
    if let Some(channel) = progress {
        let _ = channel.send(line.to_owned());
    }
}

async fn read_setup_output(reader: impl AsyncRead + Unpin, progress: Option<&Channel<String>>) -> std::io::Result<Option<String>> {
    let mut reader = BufReader::new(reader);
    let mut bytes = Vec::new();
    let mut last = None;
    while reader.read_until(b'\n', &mut bytes).await? != 0 {
        let text = String::from_utf8_lossy(&bytes);
        for line in text.lines().map(str::trim).filter(|line| !line.is_empty()) {
            let line: String = line.chars().take(1000).collect();
            log_progress(progress, &line);
            last = Some(line);
        }
        bytes.clear();
    }
    Ok(last)
}

async fn run_setup_command(mut command: Command, cwd: &Path, action: &str, progress: Option<&Channel<String>>) -> Result<()> {
    command.current_dir(fs::strip_win_prefix(&cwd.to_string_lossy()))
        .env("CI", "1").env("NO_COLOR", "1").env("npm_config_progress", "false");
    let mut child = process::spawn_captured(command)?;
    let stdout = child.stdout().take().ok_or("Setup output unavailable.")?;
    let stderr = child.stderr().take().ok_or("Setup error output unavailable.")?;
    let result = timeout(Duration::from_secs(600), async {
        tokio::try_join!(child.wait(), read_setup_output(stdout, progress), read_setup_output(stderr, progress))
    }).await;
    match result {
        Ok(Ok((status, _, _))) if status.success() => Ok(()),
        Ok(Ok((status, _, detail))) => Err(format!("{action} {}", detail.unwrap_or_else(|| status.to_string()))),
        other => {
            let _ = child.start_kill();
            let _ = timeout(Duration::from_secs(3), child.wait()).await;
            match other {
                Ok(Err(reason)) => Err(format!("{action} {reason}")),
                _ => Err(format!("{action} The command timed out.")),
            }
        }
    }
}

#[tauri::command]
pub async fn create_expo_project(parent: String, name: String, template: String, package_manager: Option<PackageManager>, progress: Channel<String>) -> Result<String> {
    if name.is_empty() || !name.as_bytes()[0].is_ascii_lowercase()
        || !name.bytes().all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit() || byte == b'-')
    {
        return Err("Use a lowercase project name with letters, numbers, and hyphens.".into());
    }
    if !matches!(template.as_str(), "default" | "blank-typescript" | "tabs" | "nativewind") {
        return Err("Choose an Expo template from the list.".into());
    }
    let setup = prepare_project(parent, &name).await?;
    let manager = package_manager.unwrap_or_default();
    let progress = Some(&progress);
    let starter = if template == "nativewind" { "default" } else { &template };
    log_progress(progress, "Creating the Expo starter project…");
    let mut command = manager.starter();
    command.args(["create-expo-app@latest", &name, "--template", starter, "--yes", "--no-install"]);
    run_setup_command(command, setup.staging.path(), "Could not create the Expo app.", progress).await?;
    log_progress(progress, "Installing Expo dependencies…");
    let mut command = manager.command();
    command.arg("install");
    run_setup_command(command, &setup.source, "Could not install Expo dependencies.", progress).await?;
    if template == "nativewind" {
        nativewind::install(&setup.source, manager, progress).await?;
    }
    log_progress(progress, "Opening the new workspace…");
    setup.finish().await
}

#[derive(Clone, Copy, Default, serde::Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum PackageManager {
    #[default]
    Npm,
    Pnpm,
    Bun,
}

impl PackageManager {
    fn command(self) -> Command {
        process::command(match self { Self::Npm => "npm", Self::Pnpm => "pnpm", Self::Bun => "bun" })
    }

    fn starter(self) -> Command {
        match self {
            Self::Npm => {
                let mut command = process::command("npx");
                command.arg("--yes");
                command
            }
            Self::Pnpm => {
                let mut command = self.command();
                command.arg("dlx");
                command
            }
            Self::Bun => {
                let mut command = self.command();
                command.arg("x");
                command
            }
        }
    }

    fn add(self, dev: bool) -> Command {
        let mut command = self.command();
        command.arg(match self { Self::Npm => "install", _ => "add" });
        if dev { command.arg("-D"); }
        command
    }
}

#[tauri::command]
pub async fn clone_project_repository(parent: String, name: String, repository: String) -> Result<String> {
    let remote = repository.trim();
    let valid = if let Some((scheme, address)) = remote.split_once("://") {
        matches!(scheme, "https" | "http" | "ssh" | "git")
            && address.split('/').next().is_some_and(|host| !host.is_empty() && (!matches!(scheme, "http" | "https") || !host.contains('@')))
    } else {
        remote.split_once(':').is_some_and(|(host, path)| host.contains('@') && !host.contains('/') && !path.is_empty())
    };
    if !valid || remote.starts_with('-') || remote.chars().any(char::is_control) {
        return Err("Enter a Git repository URL using HTTPS or SSH.".into());
    }
    let mut command = process::command("git");
    command.env("GIT_TERMINAL_PROMPT", "0").args(["clone", "--", remote, &name]);
    let setup = prepare_project(parent, &name).await?;
    run_setup_command(command, setup.staging.path(), "Could not clone the repository.", None).await?;
    setup.finish().await
}
