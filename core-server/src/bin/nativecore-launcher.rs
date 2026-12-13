#![cfg_attr(windows, windows_subsystem = "windows")]

use semver::Version;
use std::{fs, io::Write, path::{Path, PathBuf}, process::Command};

fn version(path: &Path) -> Option<Version> {
    let v = Version::parse(&fs::read_to_string(path).ok()?).ok()?;
    (v.pre.is_empty() && v.build.is_empty()).then_some(v)
}

fn runtime(base: &Path) -> PathBuf {
    let mut current = Version::parse(env!("CARGO_PKG_VERSION")).unwrap();
    let mut active = base.to_owned();
    let pointer = base.join("current-version");
    let versions = base.join("versions");
    if let Some(v) = version(&pointer) {
        let path = versions.join(v.to_string());
        if v > current && path.join("bin/nativecore64.exe").is_file() {
            active = path;
            current = v;
        }
    }
    let pending = base.join("staged-update");
    if let Some(v) = version(&pending.join(".ready")) {
        if v > current && pending.join("bin/nativecore64.exe").is_file() {
            let dest = versions.join(v.to_string());
            // Publish a single pointer atomically, leaving the previous runtime usable on failure.
            let activate = || -> std::io::Result<()> {
                fs::create_dir_all(&versions)?;
                let mut tmp = tempfile::NamedTempFile::new_in(base)?;
                write!(tmp, "{v}")?;
                tmp.as_file().sync_all()?;
                fs::rename(&pending, &dest)?;
                if let Err(err) = tmp.persist(&pointer) {
                    let _ = fs::rename(&dest, &pending);
                    return Err(err.error);
                }
                Ok(())
            };
            if activate().is_ok() { return dest; }
        }
    }
    active
}

fn main() -> std::io::Result<()> {
    let exe = std::env::current_exe()?;
    let base = exe.parent().unwrap().parent().unwrap();
    if let Ok(pid) = std::env::var("NATIVECORE_RESTART_PID").unwrap_or_default().parse::<u32>() {
        #[cfg(windows)]
        unsafe {
            use windows::Win32::{Foundation::CloseHandle, System::Threading::*};
            if let Ok(handle) = OpenProcess(PROCESS_SYNCHRONIZE, false, pid) {
                WaitForSingleObject(handle, u32::MAX);
                let _ = CloseHandle(handle);
            }
        }
    }
    let root = runtime(base);
    Command::new(root.join("bin/nativecore64.exe"))
        .env_remove("NATIVECORE_RESTART_PID")
        .args(std::env::args_os().skip(1)).spawn()?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_ready_versions_can_replace_the_active_runtime() {
        let root = tempfile::tempdir().unwrap();
        let base = root.path();
        let pending = base.join("staged-update");
        fs::create_dir_all(pending.join("bin")).unwrap();
        fs::write(pending.join("bin/nativecore64.exe"), b"test").unwrap();
        assert_eq!(runtime(base), base);
        fs::write(pending.join(".ready"), "../bad").unwrap();
        assert_eq!(runtime(base), base);
        fs::write(pending.join(".ready"), "99.0.0").unwrap();
        assert_eq!(runtime(base), base.join("versions/99.0.0"));
        assert_eq!(runtime(base), base.join("versions/99.0.0"));
        assert!(!pending.exists());
    }
}
