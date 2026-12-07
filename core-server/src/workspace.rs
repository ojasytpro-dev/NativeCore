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

    #[tokio::test]
    async fn project_info_detects_expo_router_nativewind_and_android_package() -> Result<()> {
        let temp = tempfile::tempdir().map_err(error)?;
        let root = temp.path().canonicalize().map_err(error)?;
        fs::create_dir_all(root.join("src/app")).map_err(error)?;
        fs::write(
            root.join("package.json"),
            r#"{"name":"sample-rn","dependencies":{"expo":"~53.0.0","react-native":"0.79.0","expo-router":"^5.0.0","nativewind":"^4.1.0"}}"#,
        )
        .map_err(error)?;
        fs::write(
            root.join("app.json"),
            r#"{"expo":{"scheme":"sampleapp","newArchEnabled":true,"android":{"package":"dev.nativecore.sample"}}}"#,
        )
        .map_err(error)?;
        fs::write(root.join("tsconfig.json"), "{}").map_err(error)?;
        let info = project_info(&root).await?;
        assert!(info.expo);
        assert_eq!(info.name, "sample-rn");
        assert_eq!(info.router, "Expo Router");
        assert_eq!(info.styling, "NativeWind");
        assert_eq!(info.scheme, "sampleapp");
        assert_eq!(info.android_package, "dev.nativecore.sample");
        assert!(info.typescript);
        assert!(info.new_arch);
        assert_eq!(info.routes_dir, "src/app");
        Ok(())
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectInfo {
    pub name: String,
    pub expo: bool,
    pub expo_version: String,
    pub react_native_version: String,
    pub router: String,
    pub styling: String,
    pub typescript: bool,
    pub new_arch: bool,
    pub scheme: String,
    pub android_package: String,
    pub routes_dir: String,
    pub has_android_dir: bool,
    pub dependencies: Vec<String>,
    pub dependency_versions: std::collections::BTreeMap<String, String>,
    pub scripts: std::collections::BTreeMap<String, String>,
}

fn dep_version(pkg: &serde_json::Value, name: &str) -> Option<String> {
    pkg["dependencies"][name]
        .as_str()
        .or_else(|| pkg["devDependencies"][name].as_str())
        .map(str::to_owned)
}

fn valid_android_package(name: &str) -> bool {
    !name.is_empty()
        && name.len() <= 200
        && name.contains('.')
        && !name.starts_with('.')
        && !name.ends_with('.')
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'.' || b == b'_')
}

async fn read_gradle_application_id(root: &Path) -> Option<String> {
    for rel in ["android/app/build.gradle.kts", "android/app/build.gradle"] {
        let Ok(path) = resolve(root, rel) else { continue };
        let Ok(src) = tokio::fs::read_to_string(path).await else { continue };
        for line in src.lines() {
            let trimmed = line.trim();
            if let Some(rest) = trimmed.strip_prefix("applicationId") {
                let candidate = rest
                    .trim_start_matches(|c: char| c == '=' || c.is_whitespace())
                    .trim_matches(|c: char| c == '"' || c == '\'' || c.is_whitespace());
                if valid_android_package(candidate) {
                    return Some(candidate.to_owned());
                }
            }
        }
    }
    None
}

pub async fn project_info(root: &Path) -> Result<ProjectInfo> {
    let pkg = package(root).await?;
    let expo = is_expo(&pkg);
    let expo_version = dep_version(&pkg, "expo").unwrap_or_default();
    let react_native_version = dep_version(&pkg, "react-native").unwrap_or_default();
    let router = if dep_version(&pkg, "expo-router").is_some() {
        "Expo Router"
    } else if dep_version(&pkg, "@react-navigation/native").is_some() {
        "React Navigation"
    } else {
        "None"
    }
    .to_owned();
    let styling = if dep_version(&pkg, "nativewind").is_some() {
        "NativeWind"
    } else {
        "StyleSheet"
    }
    .to_owned();
    let typescript = resolve(root, "tsconfig.json").is_ok() || dep_version(&pkg, "typescript").is_some();

    let mut scheme = expo_scheme(root).await.unwrap_or_default();
    let mut android_package = String::new();
    let mut new_arch = false;
    if let Ok(path) = resolve(root, "app.json") {
        if let Ok(bytes) = tokio::fs::read(path).await {
            if let Ok(manifest) = serde_json::from_slice::<serde_json::Value>(&bytes) {
                if let Some(p) = manifest["expo"]["android"]["package"].as_str() {
                    if valid_android_package(p) {
                        android_package = p.to_owned();
                    }
                }
                new_arch = manifest["expo"]["newArchEnabled"].as_bool().unwrap_or(false);
                if scheme.is_empty() {
                    scheme = manifest["expo"]["scheme"].as_str().unwrap_or_default().to_owned();
                }
            }
        }
    }
    if android_package.is_empty() {
        android_package = read_gradle_application_id(root).await.unwrap_or_default();
    }

    let routes_dir = ["src/app", "app"]
        .into_iter()
        .find(|rel| resolve_entry(root, rel).is_ok_and(|p| p.is_dir()))
        .unwrap_or_default()
        .to_owned();
    let has_android_dir = resolve_entry(root, "android").is_ok_and(|p| p.is_dir());

    let mut dependencies = Vec::new();
    let mut dependency_versions = std::collections::BTreeMap::new();
    for section in ["dependencies", "devDependencies"] {
        if let Some(map) = pkg[section].as_object() {
            for (k, v) in map {
                if !dependencies.contains(k) {
                    dependencies.push(k.clone());
                }
                if let Some(ver) = v.as_str() {
                    dependency_versions.entry(k.clone()).or_insert_with(|| ver.to_owned());
                }
            }
        }
    }
    dependencies.sort();

    let mut scripts = std::collections::BTreeMap::new();
    if let Some(map) = pkg["scripts"].as_object() {
        for (k, v) in map {
            if let Some(cmd) = v.as_str() {
                scripts.insert(k.clone(), cmd.to_owned());
            }
        }
    }

    Ok(ProjectInfo {
        name: pkg["name"].as_str().unwrap_or("NativeCore App").to_owned(),
        expo,
        expo_version,
        react_native_version,
        router,
        styling,
        typescript,
        new_arch,
        scheme,
        android_package,
        routes_dir,
        has_android_dir,
        dependencies,
        dependency_versions,
        scripts,
    })
}
