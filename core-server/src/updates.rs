use crate::{Result, error};
use semver::Version;
use serde::Deserialize;
use std::{
    fs,
    io::{self, BufRead, Read, Seek, Write},
    path::Path,
    time::Duration,
};
use sha2::{Digest, Sha256};

const LIMIT: u64 = 512 * 1024 * 1024;

#[derive(Deserialize)]
struct Manifest {
    version: String,
    patch_url: String,
    patch_sha256: String,
}

fn newer(version: &str, current: &str) -> Result<bool> {
    let next = Version::parse(version).map_err(error)?;
    if !next.pre.is_empty() || !next.build.is_empty() || version.len() > 32 {
        return Err("Expected a stable release version".into());
    }
    Ok(next > Version::parse(current).map_err(error)?)
}

async fn fetch(client: &reqwest::Client, url: &str, max: u64, mut out: impl Write) -> Result<String> {
    let mut response = client.get(url).send().await.map_err(error)?.error_for_status().map_err(error)?;
    let mut digest = Sha256::new();
    let mut remaining = max;
    while let Some(data) = response.chunk().await.map_err(error)? {
        remaining = remaining.checked_sub(data.len() as u64).ok_or("Update exceeds size limit")?;
        digest.update(&data);
        out.write_all(&data).map_err(error)?;
    }
    Ok(format!("{:x}", digest.finalize()))
}

async fn check_for_updates(client: &reqwest::Client, repo: &str) -> Result<Option<Manifest>> {
    check_for_updates_from(client, &format!("https://github.com/{repo}/releases"), env!("CARGO_PKG_VERSION")).await
}

async fn check_for_updates_from(client: &reqwest::Client, base: &str, current: &str) -> Result<Option<Manifest>> {
    let mut bytes = Vec::new();
    fetch(client, &format!("{base}/latest/download/latest.json"), 65536, &mut bytes).await?;
    let m: Manifest = serde_json::from_slice(&bytes).map_err(error)?;
    if !newer(&m.version, current)? {
        return Ok(None);
    }
    let v = &m.version;
    if m.patch_url != format!("{base}/download/v{v}/NativeCore-patch-{v}-win64.zip")
        || m.patch_sha256.len() != 64 || !m.patch_sha256.bytes().all(|c| c.is_ascii_hexdigit())
    {
        return Err("Unexpected GitHub release URL or digest".into());
    }
    Ok(Some(m))
}

fn patch_path(name: &str) -> bool {
    (name.starts_with("plugins/ide-platform/") || name.starts_with("plugins/lsp4ij/")
        || matches!(name, "lib/app.jar" | "product-info.json" | "bin/nativecore64.exe.vmoptions" | "bin/nativecore.properties"))
        && name.split('/').all(|s| {
            let base = s.split('.').next().unwrap_or_default().to_ascii_uppercase();
            !s.is_empty() && !s.ends_with(['.', ' ']) && !s.contains(['\\', ':', '\0'])
                && !matches!(base.as_str(), "CON" | "AUX" | "PRN" | "NUL")
                && !(base.len() == 4 && (base.starts_with("COM") || base.starts_with("LPT"))
                    && base.as_bytes()[3].is_ascii_digit())
        })
}

// Never overwrite a hard link. Populate the patch first, then link immutable files
// from the base installation, skipping the two replaced plugin trees entirely.
fn link_base(base: &Path, target: &Path, relative: &Path) -> io::Result<()> {
    for entry in fs::read_dir(base.join(relative))? {
        let entry = entry?;
        let part = relative.join(entry.file_name());
        if part == Path::new("plugins/ide-platform") || part == Path::new("plugins/lsp4ij") {
            continue;
        }
        let dest = target.join(&part);
        let kind = entry.file_type()?;
        if kind.is_dir() {
            fs::create_dir_all(&dest)?;
            link_base(base, target, &part)?;
        } else if kind.is_file() && !dest.exists() {
            fs::hard_link(entry.path(), dest)?;
        }
    }
    Ok(())
}

fn extract(input: impl Read + Seek, target: &Path) -> Result<()> {
    let mut zip = zip::ZipArchive::new(input).map_err(error)?;
    if zip.len() > 30000 { return Err("Too many patch entries".into()); }
    let mut space = 3 * LIMIT;
    for i in 0..zip.len() {
        let file = zip.by_index(i).map_err(error)?;
        if !file.is_file() || file.is_symlink() || !patch_path(file.name()) {
            return Err("Invalid patch path".into());
        }
        let dest = target.join(file.enclosed_name().ok_or("Unsafe patch path")?);
        fs::create_dir_all(dest.parent().unwrap()).map_err(error)?;
        let mut out = fs::File::create_new(dest).map_err(error)?;
        let len = io::copy(&mut file.take(space + 1), &mut out).map_err(error)?;
        space = space.checked_sub(len).ok_or("Patch expands beyond size limit")?;
    }
    Ok(())
}

fn product(root: &Path) -> Result<serde_json::Value> {
    serde_json::from_slice(&fs::read(root.join("product-info.json")).map_err(error)?).map_err(error)
}

fn prepare(base: &Path, archive: fs::File, version: &str) -> Result<()> {
    let pending = base.join("staged-update");
    let temp = tempfile::Builder::new().prefix(".ota-").tempdir_in(base).map_err(error)?;
    let target = temp.path();
    extract(archive, target)?;
    let metadata = product(target)?;
    if metadata["name"] != "NativeCore" || metadata["version"] != version
        || metadata["buildNumber"] != product(base)?["buildNumber"] {
        return Err("Incompatible patch, use the full installer".into());
    }
    for path in ["lib/app.jar", "plugins/ide-platform/native/core-server.exe",
        "plugins/ide-platform/native/nativecore-engine.exe", "plugins/ide-platform/native/models/rn_intellisense.onnx",
        "plugins/ide-platform/native/models/rn_vocab.json", "plugins/lsp4ij/lib"] {
        if !target.join(path).exists() { return Err(format!("Missing {path}")); }
    }
    for jar in ["NativeCore", "ide-platform"] {
        if !target.join(format!("plugins/ide-platform/lib/{jar}-{version}.jar")).is_file() {
            return Err(format!("Missing {jar}"));
        }
    }
    for entry in fs::read_dir(base).map_err(error)? {
        let entry = entry.map_err(error)?;
        if entry.file_type().map_err(error)?.is_file() && entry.path().extension().is_some_and(|e| e == "txt") {
            fs::hard_link(entry.path(), target.join(entry.file_name())).map_err(error)?;
        }
    }
    for folder in ["bin", "lib", "plugins", "jbr", "license", "modules"] {
        if base.join(folder).is_dir() {
            fs::create_dir_all(target.join(folder)).map_err(error)?;
            link_base(base, target, Path::new(folder)).map_err(error)?;
        }
    }
    fs::write(target.join(".ready"), version).map_err(error)?;
    if pending.exists() {
        fs::remove_dir_all(&pending).map_err(error)?;
    }
    fs::rename(target, pending).map_err(error)?;
    Ok(())
}

async fn download_update(client: &reqwest::Client, base: &Path, m: Manifest) -> Result<()> {
    let mut file = tempfile::tempfile_in(base).map_err(error)?;
    let actual = fetch(client, &m.patch_url, LIMIT, &mut file).await?;
    if !actual.eq_ignore_ascii_case(&m.patch_sha256) { return Err("Patch SHA-256 mismatch".into()); }
    file.rewind().map_err(error)?;
    let base = base.to_owned();
    tokio::task::spawn_blocking(move || prepare(&base, file, &m.version)).await.map_err(error)?
}

// Private stdio IPC. Only the IDE startup process checks GitHub. Metro, LSP and
// project engines never duplicate the request or need to start for updates.
pub async fn run() -> Result<()> {
    let exe = std::env::current_exe().map_err(error)?;
    let root = exe.ancestors().nth(4).ok_or("Invalid install layout")?;
    let base = if root.parent().is_some_and(|p| p.ends_with("versions")) {
        root.ancestors().nth(2).ok_or("Invalid update location")?
    } else { root };
    if !base.join("bin/nativecore-launcher.exe").is_file() { return Ok(()); }
    let pending = base.join("staged-update");
    if let Ok(v) = fs::read_to_string(pending.join(".ready")) {
        if newer(&v, env!("CARGO_PKG_VERSION")).unwrap_or(false)
            && pending.join("bin/nativecore64.exe").is_file() {
            println!("ready {v}");
            return Ok(());
        }
        let _ = fs::remove_dir_all(&pending);
    }
    let repo = fs::read_to_string(base.join("bin/repository.txt")).map_err(error)?;
    let client = reqwest::Client::builder().https_only(true).connect_timeout(Duration::from_secs(10))
        .timeout(Duration::from_secs(600)).user_agent("NativeCore-Updates").build().map_err(error)?;
    let Some(m) = check_for_updates(&client, repo.trim()).await? else { return Ok(()) };
    let version = m.version.clone();
    println!("available {version}");
    io::stdout().flush().map_err(error)?;
    if io::stdin().lock().lines().next().transpose().map_err(error)?.as_deref() == Some("download_update") {
        download_update(&client, base, m).await?;
        println!("ready {version}");
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    // Run after package-ota.ps1. Only the isolated temporary tree is mutated.
    #[test]
    #[ignore = "requires a locally packaged Windows release"]
    fn verify_release_patch() {
        let repo = Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap();
        let dist = repo.join("dist");
        let manifest: Manifest = serde_json::from_slice(&fs::read(dist.join("latest.json")).unwrap()).unwrap();
        assert_eq!(manifest.version, env!("CARGO_PKG_VERSION"));
        let name = manifest.patch_url.rsplit('/').next().unwrap();
        let mut file = fs::File::open(dist.join(name)).unwrap();
        let mut hash = Sha256::new();
        io::copy(&mut file, &mut hash).unwrap();
        assert_eq!(format!("{:x}", hash.finalize()), manifest.patch_sha256);
        file.rewind().unwrap();
        let fixture = tempfile::tempdir().unwrap();
        let base = fixture.path();
        let stage = fs::read_to_string(repo.join("build/nativecore-platform.path")).unwrap();
        fs::copy(Path::new(stage.trim()).join("product-info.json"), base.join("product-info.json")).unwrap();
        fs::create_dir(base.join("bin")).unwrap();
        fs::write(base.join("bin/nativecore64.exe"), b"unchanged").unwrap();
        fs::create_dir_all(base.join("plugins/ide-platform/lib")).unwrap();
        fs::write(base.join("plugins/ide-platform/lib/old.jar"), b"old").unwrap();
        prepare(base, file, &manifest.version).unwrap();
        let staged = base.join("staged-update");
        assert_eq!(fs::read_to_string(staged.join(".ready")).unwrap(), manifest.version);
        assert_eq!(fs::read(staged.join("bin/nativecore64.exe")).unwrap(), b"unchanged");
        assert!(!staged.join("plugins/ide-platform/lib/old.jar").exists());
        assert!(base.join("plugins/ide-platform/lib/old.jar").is_file());
    }

    #[test]
    fn rejects_downgrades_and_escapes() {
        assert!(newer("3.0.10", "3.0.5").unwrap());
        assert!(!newer("3.0.4", "3.0.5").unwrap());
        assert!(newer("3.0.6-rc.1", "3.0.5").is_err());
        for path in ["../file", "plugins/ide-platform/../../bad", "plugins/ide-platform/x:ads",
                     "plugins/ide-platform/NUL.txt", "plugins/ide-platform/..\\bad", "bin/nativecore-launcher.exe"] {
            assert!(!patch_path(path));
        }
        assert!(patch_path("plugins/ide-platform/native/core-server.exe"));
    }

    #[tokio::test]
    async fn test_ota_check_download_and_stage() {
        use axum::{Router, routing::get};
        use std::io::Cursor;
        use zip::write::SimpleFileOptions;

        let version = "99.0.0";
        let mut buf = Cursor::new(Vec::new());
        {
            let mut zw = zip::ZipWriter::new(&mut buf);
            let opts = SimpleFileOptions::default();
            let info = serde_json::json!({
                "name": "NativeCore",
                "version": version,
                "buildNumber": "252.28238.7"
            })
            .to_string();
            for (path, body) in [
                ("product-info.json", info.as_bytes()),
                ("lib/app.jar", b"app-new"),
                ("plugins/ide-platform/lib/NativeCore-99.0.0.jar", b"nc-new"),
                ("plugins/ide-platform/lib/ide-platform-99.0.0.jar", b"ide-new"),
                ("plugins/ide-platform/native/core-server.exe", b"cs-new"),
                ("plugins/ide-platform/native/nativecore-engine.exe", b"eng-new"),
                ("plugins/ide-platform/native/models/rn_intellisense.onnx", b"onnx"),
                ("plugins/ide-platform/native/models/rn_vocab.json", b"{}"),
                ("plugins/lsp4ij/lib/lsp4ij.jar", b"lsp-new"),
            ] {
                zw.start_file(path, opts).unwrap();
                zw.write_all(body).unwrap();
            }
            zw.finish().unwrap();
        }
        let zip_bytes = buf.into_inner();
        let sha256 = format!("{:x}", Sha256::digest(&zip_bytes));

        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let base_url = format!("http://{addr}");
        let manifest_json = serde_json::json!({
            "version": version,
            "patch_url": format!("{base_url}/download/v{version}/NativeCore-patch-{version}-win64.zip"),
            "patch_sha256": sha256
        })
        .to_string();
        let zip_arc = std::sync::Arc::new(zip_bytes);
        let app = Router::new()
            .route("/latest/download/latest.json", get(move || {
                let body = manifest_json.clone();
                async move { body }
            }))
            .route(&format!("/download/v{version}/NativeCore-patch-{version}-win64.zip"), get(move || {
                let body = zip_arc.clone();
                async move { (*body).clone() }
            }));
        let server = tokio::spawn(async move { axum::serve(listener, app).await.unwrap(); });

        let fixture = tempfile::tempdir().unwrap();
        let install = fixture.path();
        fs::write(
            install.join("product-info.json"),
            r#"{"name":"NativeCore","version":"3.0.6","buildNumber":"252.28238.7"}"#,
        )
        .unwrap();
        fs::create_dir_all(install.join("bin")).unwrap();
        fs::write(install.join("bin/nativecore64.exe"), b"unchanged-launcher").unwrap();
        fs::create_dir_all(install.join("plugins/ide-platform/lib")).unwrap();
        fs::write(install.join("plugins/ide-platform/lib/old.jar"), b"old-jar").unwrap();
        // Pre-populate a stale incomplete staged-update to verify self-healing replacement.
        fs::create_dir_all(install.join("staged-update")).unwrap();
        fs::write(install.join("staged-update/stale"), b"leftover").unwrap();

        let client = reqwest::Client::new();
        let manifest = check_for_updates_from(&client, &base_url, "3.0.6").await.unwrap().expect("update available");
        assert_eq!(manifest.version, version);
        download_update(&client, install, manifest).await.unwrap();

        let staged = install.join("staged-update");
        assert_eq!(fs::read_to_string(staged.join(".ready")).unwrap(), version);
        assert_eq!(fs::read(staged.join("bin/nativecore64.exe")).unwrap(), b"unchanged-launcher");
        assert_eq!(fs::read(staged.join("plugins/ide-platform/lib/ide-platform-99.0.0.jar")).unwrap(), b"ide-new");
        assert!(!staged.join("plugins/ide-platform/lib/old.jar").exists());
        assert!(!staged.join("stale").exists());
        assert!(install.join("plugins/ide-platform/lib/old.jar").is_file());

        server.abort();
    }
}
