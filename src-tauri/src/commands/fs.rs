use crate::state::{Result, State, blocking, error};
use notify::{Event, EventKind, RecursiveMode, Watcher};
use serde::Serialize;
use std::{
    fs,
    io::Write,
    path::{Component, Path, PathBuf},
};
use tauri::{AppHandle, Emitter};
use tauri_plugin_dialog::DialogExt;
use tauri_plugin_opener::OpenerExt;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Project {
    name: String,
    path: PathBuf,
    git_branch: String,
    framework: &'static str,
    nativewind: bool,
}

pub fn strip_win_prefix(path: &str) -> String {
    #[cfg(windows)]
    let normalized = path.replace('/', "\\");
    #[cfg(windows)]
    let path = normalized.as_str();
    if let Some(unc) = path.get(..8).filter(|prefix| prefix.eq_ignore_ascii_case(r"\\?\UNC\")) {
        return format!(r"\\{}", &path[unc.len()..]);
    }
    path.strip_prefix(r"\\?\").unwrap_or(path).to_owned()
}

pub fn project_paths_equal(left: &Path, right: &Path) -> bool {
    let left = strip_win_prefix(&left.to_string_lossy());
    let right = strip_win_prefix(&right.to_string_lossy());
    #[cfg(windows)]
    return Path::new(&left.to_lowercase()) == Path::new(&right.to_lowercase());
    #[cfg(not(windows))]
    return Path::new(&left) == Path::new(&right);
}

#[derive(Serialize)]
pub struct FileNode {
    id: String,
    name: String,
    path: String,
    kind: &'static str,
    language: Option<&'static str>,
    children: Option<Vec<FileNode>>,
    size: Option<u64>,
}

fn ignored(name: &std::ffi::OsStr) -> bool {
    name.eq_ignore_ascii_case(".git") || name.eq_ignore_ascii_case("node_modules")
}

fn language(path: &Path) -> &'static str {
    match path.extension().and_then(|ext| ext.to_str()).unwrap_or("").to_ascii_lowercase().as_str() {
        "ts" | "tsx" => "typescript",
        "js" | "jsx" | "mjs" | "cjs" => "javascript",
        "json" => "json",
        "css" => "css",
        "html" => "html",
        "md" => "markdown",
        "xml" => "xml",
        "kt" | "kts" => "kotlin",
        "java" => "java",
        "gradle" | "groovy" => "groovy",
        "rs" => "rust",
        _ => "plaintext",
    }
}

fn tree(root: &Path, directory: &Path) -> Result<Vec<FileNode>> {
    let mut nodes = Vec::new();
    for entry in fs::read_dir(directory).map_err(error)? {
        let entry = entry.map_err(error)?;
        if ignored(&entry.file_name()) {
            continue;
        }
        let metadata = entry.metadata().map_err(error)?;
        #[cfg(windows)]
        {
            use std::os::windows::fs::MetadataExt;
            if metadata.file_attributes() & 0x400 != 0 {
                continue;
            }
        }
        if !metadata.is_file() && !metadata.is_dir() {
            continue;
        }
        let path = entry.path();
        let relative = path.strip_prefix(root).map_err(error)?;
        let relative = relative.iter().map(|part| part.to_string_lossy()).collect::<Vec<_>>().join("/");
        let is_dir = metadata.is_dir();
        nodes.push(FileNode {
            id: relative.clone(),
            name: entry.file_name().to_string_lossy().into_owned(),
            path: relative,
            kind: if is_dir { "folder" } else { "file" },
            language: (!is_dir).then(|| language(&path)),
            children: if is_dir { Some(tree(root, &path)?) } else { None },
            size: (!is_dir).then(|| metadata.len()),
        });
    }
    nodes.sort_by(|a, b| b.kind.cmp(a.kind).then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase())));
    Ok(nodes)
}

pub async fn package(root: &Path) -> Result<serde_json::Value> {
    let path = root.join("package.json");
    let path = match tokio::fs::canonicalize(path).await {
        Ok(path) if path.starts_with(root) => path,
        Ok(_) => return Err("package.json points outside the selected project.".into()),
        Err(err) if err.kind() == std::io::ErrorKind::NotFound => return Ok(serde_json::Value::Null),
        Err(err) => return Err(error(err)),
    };
    let source = tokio::fs::read(path).await.map_err(error)?;
    serde_json::from_slice(&source).map_err(error)
}

pub fn is_expo(package: &serde_json::Value) -> bool {
    package["dependencies"]["expo"].is_string() || package["devDependencies"]["expo"].is_string()
}

#[tauri::command]
pub async fn pick_project_folder(app: AppHandle, state: State<'_>, initial_path: Option<PathBuf>) -> Result<Option<Project>> {
    let folder = match initial_path {
        Some(path) => Some(PathBuf::from(strip_win_prefix(&path.to_string_lossy()))),
        None => choose_directory(&app, "Open React Native / Expo Project").await?,
    };
    let Some(folder) = folder else { return Ok(None); };
    open_project_folder(app, state, folder).await.map(Some)
}

pub async fn choose_directory(app: &AppHandle, title: &str) -> Result<Option<PathBuf>> {
    let (send, receive) = tokio::sync::oneshot::channel();
    app.dialog().file().set_title(title).pick_folder(move |folder| {
        let _ = send.send(folder);
    });
    receive.await.map_err(error)?.map(|folder| folder.into_path().map_err(error)).transpose()
}

async fn open_project_folder(app: AppHandle, state: State<'_>, folder: PathBuf) -> Result<Project> {
    let root = tokio::fs::canonicalize(&folder).await
        .map_err(|reason| format!("Could not open {}. {reason}", folder.display()))?;
    if !root.is_dir() { return Err("Choose a project folder.".into()); }
    let manifest = package(&root).await.unwrap_or_default();
    let framework = if is_expo(&manifest) { "expo" } else { "react-native-cli" };
    let nativewind = manifest["dependencies"]["nativewind"].is_string()
        || manifest["devDependencies"]["nativewind"].is_string();
    let git_branch = git_branch(&root).await;
    let mut state = state.lock().await;
    state.ensure_active()?;
    let watch_root = root.clone();
    let mut watcher = notify::recommended_watcher(move |event: notify::Result<Event>| {
        if let Ok(event) = event
            && matches!(event.kind, EventKind::Create(_) | EventKind::Modify(_) | EventKind::Remove(_))
            && event.paths.iter().any(|path| path.strip_prefix(&watch_root).is_ok_and(|relative| !relative.iter().any(ignored)))
        {
            let _ = app.emit("fs-changed", strip_win_prefix(&watch_root.to_string_lossy()));
        }
    }).map_err(error)?;
    watcher.watch(&root, RecursiveMode::Recursive).map_err(error)?;
    state.project = Some(root.clone());
    state.watcher = Some(watcher);
    let name = root.file_name().unwrap_or(root.as_os_str()).to_string_lossy().into_owned();
    let path = PathBuf::from(strip_win_prefix(&root.to_string_lossy()));
    Ok(Project { name, path, git_branch, framework, nativewind })
}

async fn git_branch(root: &Path) -> String {
    let mut command = super::process::command("git");
    command.args(["branch", "--show-current"]).current_dir(strip_win_prefix(&root.to_string_lossy()));
    super::process::output(command).await.ok().map(|bytes| String::from_utf8_lossy(&bytes).trim().to_owned())
        .filter(|name| !name.is_empty()).unwrap_or_else(|| "—".into())
}

pub async fn project_root(state: &State<'_>, requested: Option<&str>) -> Result<PathBuf> {
    let state = state.lock().await;
    state.ensure_active()?;
    let root = state.project.as_ref().ok_or("Open a project folder first.")?;
    if requested.is_some_and(|path| !project_paths_equal(Path::new(path), root)) {
        return Err("The requested folder is no longer the active project.".into());
    }
    Ok(root.clone())
}

fn project_relative(relative: &str) -> Result<&Path> {
    let relative = Path::new(relative);
    if relative.as_os_str().is_empty() || relative.components().any(|part| {
        !matches!(part, Component::Normal(name) if !ignored(name) && !name.to_string_lossy().contains(':'))
    }) {
        return Err("Expected a path inside the selected project.".into());
    }
    Ok(relative)
}

fn resolve_entry(root: &Path, relative: &str) -> Result<PathBuf> {
    let relative = project_relative(relative)?;
    let mut candidate = root.to_path_buf();
    for part in relative {
        candidate.push(part);
        let metadata = fs::symlink_metadata(&candidate).map_err(error)?;
        if metadata.file_type().is_symlink() {
            return Err("Project links cannot be modified.".into());
        }
        #[cfg(windows)]
        {
            use std::os::windows::fs::MetadataExt;
            if metadata.file_attributes() & 0x400 != 0 {
                return Err("Project links cannot be modified.".into());
            }
        }
    }
    let path = fs::canonicalize(root.join(relative)).map_err(error)?;
    if path == root || !path.starts_with(root) {
        return Err("Expected a path inside the selected project.".into());
    }
    Ok(path)
}

fn resolve(root: &Path, relative: &str) -> Result<PathBuf> {
    let path = resolve_entry(root, relative)?;
    if !path.is_file() {
        return Err("Expected a file inside the selected project.".into());
    }
    Ok(path)
}

pub fn entry_name(name: &str) -> Result<&Path> {
    let candidate = project_relative(name)?;
    if candidate.file_name().and_then(|part| part.to_str()) != Some(name)
        || name.ends_with(['.', ' '])
        || name.chars().any(|ch| ch.is_control() || r#"\/:*?"<>|"#.contains(ch))
    {
        return Err("Enter a single valid file or folder name.".into());
    }
    Ok(candidate)
}

#[tauri::command]
pub async fn create_project_entry(state: State<'_>, root_path: String, parent: String, name: String, folder: bool) -> Result<String> {
    let root = project_root(&state, Some(&root_path)).await?;
    blocking(move || {
        let name = entry_name(&name)?;
        let directory = if parent.is_empty() { root.clone() } else { resolve_entry(&root, &parent)? };
        let target = directory.join(name);
        if folder {
            fs::create_dir(target).map_err(error)?;
        } else {
            fs::OpenOptions::new().write(true).create_new(true).open(target).map_err(error)?;
        }
        Ok(if parent.is_empty() { name.to_string_lossy().into_owned() } else { format!("{parent}/{}", name.display()) })
    }).await
}

#[tauri::command]
pub async fn rename_project_entry(state: State<'_>, root_path: String, entry_path: String, name: String, destination_parent: Option<String>) -> Result<String> {
    let root = project_root(&state, Some(&root_path)).await?;
    blocking(move || {
        let source = resolve_entry(&root, &entry_path)?;
        let name = entry_name(&name)?;
        let parent = match destination_parent.as_deref() {
            Some("") => root.clone(),
            Some(path) => resolve_entry(&root, path)?,
            None => source.parent().ok_or("Project entry has no parent.")?.to_path_buf(),
        };
        if !parent.is_dir() || parent.starts_with(&source) {
            return Err("Choose a folder outside the entry being moved.".into());
        }
        let destination = parent.join(name);
        if destination != source {
            let case_only = source.parent() == Some(parent.as_path())
                && source.file_name().is_some_and(|old| cfg!(windows) && old.eq_ignore_ascii_case(name.as_os_str()));
            if destination.symlink_metadata().is_ok() && !case_only {
                return Err("An entry with that name already exists.".into());
            }
            rename_without_replace(&source, &destination)?;
        }
        Ok(destination.strip_prefix(&root).map_err(error)?.to_string_lossy().replace('\\', "/"))
    }).await
}

#[cfg(windows)]
pub fn rename_without_replace(source: &Path, destination: &Path) -> Result<()> {
    use std::os::windows::ffi::OsStrExt;
    use windows::{Win32::Storage::FileSystem::MoveFileW, core::PCWSTR};
    let source: Vec<u16> = source.as_os_str().encode_wide().chain(Some(0)).collect();
    let destination: Vec<u16> = destination.as_os_str().encode_wide().chain(Some(0)).collect();
    unsafe { MoveFileW(PCWSTR(source.as_ptr()), PCWSTR(destination.as_ptr())) }.map_err(error)
}

#[cfg(not(windows))]
pub fn rename_without_replace(source: &Path, destination: &Path) -> Result<()> {
    fs::rename(source, destination).map_err(error)
}

#[tauri::command]
pub async fn delete_project_entry(state: State<'_>, root_path: String, entry_path: String) -> Result<()> {
    let root = project_root(&state, Some(&root_path)).await?;
    blocking(move || {
        let path = resolve_entry(&root, &entry_path)?;
        if path.is_dir() { fs::remove_dir_all(path) } else { fs::remove_file(path) }.map_err(error)
    }).await
}

#[tauri::command]
pub async fn reveal_project_entry(app: AppHandle, state: State<'_>, root_path: String, entry_path: String) -> Result<()> {
    let root = project_root(&state, Some(&root_path)).await?;
    blocking(move || {
        let path = if entry_path.is_empty() { root } else { resolve_entry(&root, &entry_path)? };
        app.opener().reveal_item_in_dir(strip_win_prefix(&path.to_string_lossy())).map_err(error)
    }).await
}

#[tauri::command]
pub async fn list_project_files(state: State<'_>, root_path: String) -> Result<Vec<FileNode>> {
    let root = project_root(&state, Some(&root_path)).await?;
    blocking(move || tree(&root, &root)).await
}

#[tauri::command]
pub async fn read_project_file(state: State<'_>, file_path: String) -> Result<String> {
    let root = project_root(&state, None).await?;
    blocking(move || fs::read_to_string(resolve(&root, &file_path)?).map_err(error)).await
}

#[tauri::command]
pub async fn read_project_image(state: State<'_>, root_path: String, file_path: String) -> Result<tauri::ipc::Response> {
    const MAX_IMAGE_BYTES: u64 = 64 * 1024 * 1024;
    let root = project_root(&state, Some(&root_path)).await?;
    blocking(move || {
        use std::io::Read;
        let path = resolve(&root, &file_path)?;
        let extension = path.extension().and_then(|extension| extension.to_str()).map(str::to_ascii_lowercase);
        if !matches!(extension.as_deref(), Some("png" | "jpg" | "jpeg" | "svg" | "webp")) {
            return Err("Unsupported image format.".into());
        }
        let file = fs::File::open(path).map_err(error)?;
        let mut bytes = Vec::new();
        file.take(MAX_IMAGE_BYTES + 1).read_to_end(&mut bytes).map_err(error)?;
        if bytes.len() as u64 > MAX_IMAGE_BYTES {
            return Err("Image previews support files up to 64 MB.".into());
        }
        Ok(tauri::ipc::Response::new(bytes))
    }).await
}

#[tauri::command]
pub async fn write_project_file(state: State<'_>, file_path: String, content: String, root_path: Option<String>) -> Result<()> {
    let root = project_root(&state, root_path.as_deref()).await?;
    blocking(move || {
        let path = resolve(&root, &file_path)?;
        let mut file = tempfile::NamedTempFile::new_in(path.parent().ok_or("Missing parent directory.")?).map_err(error)?;
        file.write_all(content.as_bytes()).map_err(error)?;
        file.as_file().set_permissions(fs::metadata(&path).map_err(error)?.permissions()).map_err(error)?;
        file.persist(path).map_err(error)?;
        Ok(())
    }).await
}
