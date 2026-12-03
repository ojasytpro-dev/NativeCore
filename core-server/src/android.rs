use crate::{Result, process};
use serde::Serialize;
use std::path::PathBuf;
use tokio::process::Command;

fn sdk_roots() -> Vec<PathBuf> {
    let mut roots = Vec::new();
    for key in ["ANDROID_HOME", "ANDROID_SDK_ROOT"] {
        if let Some(value) = std::env::var_os(key) {
            let path = PathBuf::from(value);
            if !roots.contains(&path) {
                roots.push(path);
            }
        }
    }
    #[cfg(windows)]
    if let Some(local) = std::env::var_os("LOCALAPPDATA")
        .map(PathBuf::from)
        .or_else(|| {
            std::env::var_os("USERPROFILE")
                .map(|home| PathBuf::from(home).join("AppData").join("Local"))
        })
    {
        let path = local.join("Android").join("Sdk");
        if !roots.contains(&path) {
            roots.push(path);
        }
    }
    roots
}

fn resolve_sdk_binary(tool: &str, folder: &str) -> Option<PathBuf> {
    let executable = if cfg!(windows) {
        format!("{tool}.exe")
    } else {
        tool.into()
    };
    sdk_roots()
        .into_iter()
        .map(|root| {
            if folder.is_empty() {
                root.join(&executable)
            } else {
                root.join(folder).join(&executable)
            }
        })
        .find(|path| path.is_file())
}

fn find_on_path(tool: &str) -> Option<PathBuf> {
    let executable = if cfg!(windows) {
        format!("{tool}.exe")
    } else {
        tool.into()
    };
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
        format!("Android Platform-Tools ({executable}) not found in Android SDK or PATH. Set ANDROID_HOME to your SDK directory.")
    })
}

pub fn adb() -> Result<Command> {
    let path = resolve_adb_path()?;
    let command = process::command(&path.to_string_lossy());

    Ok(command)
}

pub fn valid_serial(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 256
        && !id.starts_with('-')
        && id
            .bytes()
            .all(|byte| byte.is_ascii_alphanumeric() || b"._:-[]".contains(&byte))
}

#[derive(Serialize)]
pub struct Device {
    id: String,
    name: String,
    kind: &'static str,
}

pub async fn devices() -> Result<Vec<Device>> {
    let mut command = adb()?;
    command.args(["devices", "-l"]);
    let bytes = process::output(command).await?;
    Ok(String::from_utf8_lossy(&bytes)
        .lines()
        .skip_while(|line| !line.starts_with("List of devices"))
        .skip(1)
        .filter_map(|line| {
            let mut fields = line.split_whitespace();
            let id = fields.next()?;
            if fields.next()? != "device" || !valid_serial(id) {
                return None;
            }
            let name = fields
                .find_map(|field| field.strip_prefix("model:"))
                .unwrap_or(id)
                .replace('_', " ");
            Some(Device {
                id: id.into(),
                name,
                kind: if id.starts_with("emulator-") {
                    "emulator"
                } else {
                    "physical"
                },
            })
        })
        .collect())
}

pub fn for_device(serial: &str) -> Result<Command> {
    if !valid_serial(serial) {
        return Err("Select a valid Android device.".into());
    }
    let mut command = adb()?;
    command.args(["-s", serial]);
    Ok(command)
}

pub async fn args(serial: &str, args: &[&str]) -> Result<Vec<u8>> {
    let mut command = for_device(serial)?;
    command.args(args);
    process::output(command).await
}

pub fn deep_link_uri(uri: &str) -> Result<String> {
    if uri.len() > 4096
        || !uri.split_once("://").is_some_and(|(scheme, _)| {
            scheme
                .as_bytes()
                .first()
                .is_some_and(u8::is_ascii_alphabetic)
                && scheme
                    .bytes()
                    .all(|byte| byte.is_ascii_alphanumeric() || b"+.-".contains(&byte))
        })
        || uri.chars().any(char::is_control)
    {
        return Err("Enter an absolute deep link such as myapp://profile.".into());
    }
    // The Android shell performs its own argument parsing after ADB.
    Ok(format!("'{}'", uri.replace('\'', "'\"'\"'")))
}
