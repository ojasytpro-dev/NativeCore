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

pub async fn toggle_night(serial: &str) -> Result<Vec<u8>> {
    let config = args(serial, &["shell", "cmd", "activity", "get-config"]).await?;
    let text = String::from_utf8_lossy(&config);
    let mode = next_night_mode(&text)?;
    args(serial, &["shell", "cmd", "uimode", "night", mode]).await
}

fn next_night_mode(config: &str) -> Result<&'static str> {
    let line = config.lines().find_map(|line| line.trim().strip_prefix("config:"))
        .ok_or("Could not read Android's active theme.")?;
    // Android omits the night qualifier in some light-mode configurations.
    Ok(if line.trim().split('-').any(|part| part == "night") { "no" } else { "yes" })
}

pub async fn launch_preview(serial: &str, package: &str, expo: bool) -> Result<bool> {
    // Only bring up an installed debug build of this workspace, or its Expo Go URL.
    if !package.is_empty() && is_debuggable(serial, package).await? {
        let output = args(serial, &["shell", "am", "start", "-W", "-a", "android.intent.action.MAIN",
            "-c", "android.intent.category.LAUNCHER", "-p", package]).await?;
        let status = String::from_utf8_lossy(&output);
        if status.contains("Error:") {
            return Err(status.trim().to_owned());
        }
        return Ok(status.contains("Warning:") || status.contains("LaunchState: HOT"));
    }
    if expo && !args(serial, &["shell", "pm", "path", "host.exp.exponent"]).await?.is_empty() {
        args(serial, &["shell", "am", "start", "-a", "android.intent.action.VIEW",
            "-d", "exp://127.0.0.1:8081", "-p", "host.exp.exponent"]).await?;
        return Ok(false);
    }
    Err("Metro connected. Use Run on Android to install the project's debug build.".into())
}

async fn is_debuggable(serial: &str, package: &str) -> Result<bool> {
    let flags = args(serial, &["shell", "dumpsys", "package", package]).await?;
    Ok(String::from_utf8_lossy(&flags).lines().any(|line| {
        let line = line.trim();
        (line.starts_with("flags=[") || line.starts_with("pkgFlags=["))
            && line.split_whitespace().any(|word| word == "DEBUGGABLE")
    }))
}

pub async fn uninstall_debug(serial: &str, package: &str) -> Result<()> {
    // run-as refuses non-debuggable apps. Check its output even on old ADB versions.
    let uid = args(serial, &["shell", "run-as", package, "id", "-u"]).await?;
    if String::from_utf8_lossy(&uid).trim().parse::<u32>().is_err() {
        return Err("Cannot verify that the installed app is debuggable.".into());
    }
    let result = args(serial, &["uninstall", package]).await?;
    if !String::from_utf8_lossy(&result).lines().any(|line| line.trim() == "Success") {
        return Err("Android did not confirm uninstall. Reinstall stopped.".into());
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn toggle_uses_active_configuration() {
        assert_eq!(next_night_mode("config: en-rUS-night-xhdpi-v35").unwrap(), "no");
        assert_eq!(next_night_mode("config: en-notnight-xhdpi").unwrap(), "yes");
        assert!(next_night_mode("Error: unknown command").is_err());
    }

    #[test]
    fn deep_links_are_one_shell_argument() {
        assert_eq!(deep_link_uri("demo://page?a=1&b=2").unwrap(), "'demo://page?a=1&b=2'");
        assert!(deep_link_uri("not a URI").is_err());
    }
}
