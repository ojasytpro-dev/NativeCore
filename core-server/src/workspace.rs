use crate::{Result, error};
use serde::Serialize;
use std::{
    fs,
    io::Write,
    path::{Component, Path, PathBuf},
};

pub fn strip_win_prefix(path: &str) -> String {
    #[cfg(windows)]
    let normalized = path.replace('/', "\\");
    #[cfg(windows)]
    let path = normalized.as_str();
    if let Some(unc) = path
        .get(..8)
        .filter(|prefix| prefix.eq_ignore_ascii_case(r"\\?\UNC\"))
    {
        return format!(r"\\{}", &path[unc.len()..]);
    }
    path.strip_prefix(r"\\?\").unwrap_or(path).to_owned()
}

fn ignored(name: &std::ffi::OsStr) -> bool {
    name.eq_ignore_ascii_case(".git") || name.eq_ignore_ascii_case("node_modules")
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

pub async fn package(root: &Path) -> Result<serde_json::Value> {
    let path = root.join("package.json");
    let path = match tokio::fs::canonicalize(path).await {
        Ok(path) if path.starts_with(root) => path,
        Ok(_) => return Err("package.json points outside the selected project.".into()),
        Err(err) if err.kind() == std::io::ErrorKind::NotFound => {
            return Ok(serde_json::Value::Null);
        }
        Err(err) => return Err(error(err)),
    };
    let source = tokio::fs::read(path).await.map_err(error)?;
    serde_json::from_slice(&source).map_err(error)
}

pub fn is_expo(package: &serde_json::Value) -> bool {
    package["dependencies"]["expo"].is_string() || package["devDependencies"]["expo"].is_string()
}

pub async fn expo_scheme(root: &Path) -> Option<String> {
    let path = resolve(root, "app.json").ok()?;
    let bytes = tokio::fs::read(path).await.ok()?;
    let manifest: serde_json::Value = serde_json::from_slice(&bytes).ok()?;
    let scheme = &manifest["expo"]["scheme"];
    scheme
        .as_str()
        .or_else(|| scheme.as_array()?.iter().find_map(|entry| entry.as_str()))
        .map(str::to_owned)
}

pub async fn open(path: &str) -> Result<PathBuf> {
    let path = tokio::fs::canonicalize(path).await.map_err(error)?;
    if !path.is_dir() {
        return Err("Select a workspace directory.".into());
    }
    Ok(path)
}

pub fn read(root: &Path, relative: &str) -> Result<String> {
    let path = resolve(root, relative)?;
    if fs::metadata(&path).map_err(error)?.len() > 4 * 1024 * 1024 {
        return Err("The editor supports UTF-8 text files up to 4 MiB.".into());
    }
    fs::read_to_string(path).map_err(error)
}

pub fn save(root: &Path, relative: &str, content: &str) -> Result<()> {
    let path = resolve(root, relative)?;
    let mut file =
        tempfile::NamedTempFile::new_in(path.parent().ok_or("Missing parent")?).map_err(error)?;
    file.write_all(content.as_bytes()).map_err(error)?;
    file.as_file()
        .set_permissions(fs::metadata(&path).map_err(error)?.permissions())
        .map_err(error)?;
    file.persist(path).map_err(error)?;
    Ok(())
}

#[derive(Serialize)]
pub struct Route {
    name: String,
    kind: &'static str,
    path: String,
    file: String,
    dynamic: bool,
    children: Vec<Route>,
}

pub fn routes(root: &Path) -> Result<Vec<Route>> {
    let app = ["src/app", "app"]
        .into_iter()
        .find_map(|p| resolve_entry(root, p).ok().filter(|path| path.is_dir()));
    app.map_or(Ok(Vec::new()), |app| route_tree(root, &app, "", 0))
}

fn route_tree(root: &Path, folder: &Path, prefix: &str, depth: usize) -> Result<Vec<Route>> {
    if depth >= 64 {
        return Err("Expo Router directory nesting exceeds 64 levels.".into());
    }
    let mut routes = Vec::new();
    for entry in fs::read_dir(folder).map_err(error)? {
        let entry = entry.map_err(error)?;
        let path = entry.path();
        let relative = path
            .strip_prefix(root)
            .map_err(error)?
            .to_string_lossy()
            .replace('\\', "/");
        let Ok(path) = resolve_entry(root, &relative) else {
            continue;
        };
        let name = entry.file_name().to_string_lossy().into_owned();
        if name.starts_with('.') {
            continue;
        }
        if path.is_dir() {
            let url = route_path(prefix, &name);
            routes.push(Route {
                dynamic: url.contains('['),
                name,
                kind: "group",
                file: relative,
                children: route_tree(root, &path, &url, depth + 1)?,
                path: url,
            });
        } else if path
            .extension()
            .and_then(|ext| ext.to_str())
            .is_some_and(|ext| matches!(ext, "tsx" | "jsx" | "ts" | "js"))
        {
            let stem = path
                .file_stem()
                .and_then(|stem| stem.to_str())
                .unwrap_or_default();
            if stem.starts_with('+')
                || stem.ends_with(".d")
                || stem.ends_with(".test")
                || stem.ends_with(".spec")
            {
                continue;
            }
            let layout = stem == "_layout";
            let url = route_path(prefix, if layout || stem == "index" { "" } else { stem });
            routes.push(Route {
                dynamic: url.contains('['),
                name,
                kind: if layout { "layout" } else { "screen" },
                path: if url.is_empty() { "/".into() } else { url },
                file: relative,
                children: Vec::new(),
            });
        }
    }
    routes.sort_by(|a, b| a.name.cmp(&b.name));
    Ok(routes)
}

fn route_path(prefix: &str, segment: &str) -> String {
    if segment.is_empty() || (segment.starts_with('(') && segment.ends_with(')')) {
        prefix.into()
    } else {
        format!("{prefix}/{segment}")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn expo_groups_are_omitted_but_dynamic_segments_are_preserved() -> Result<()> {
        let temp = tempfile::tempdir().map_err(error)?;
        let root = temp.path().canonicalize().map_err(error)?;
        let app = root.join("src/app/(tabs)/posts");
        fs::create_dir_all(&app).map_err(error)?;
        fs::write(app.join("[id].tsx"), "").map_err(error)?;
        fs::write(root.join("src/app/_layout.tsx"), "").map_err(error)?;
        fs::write(root.join("src/app/index.tsx"), "").map_err(error)?;
        let tree = routes(&root)?;
        assert_eq!(tree[1].kind, "layout");
        assert_eq!(tree[2].path, "/");
        let route = &tree[0].children[0].children[0];
        assert_eq!(route.path, "/posts/[id]");
        assert!(route.dynamic);
        assert!(read(&root, "../outside.tsx").is_err());
        Ok(())
    }
}
