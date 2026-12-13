use crate::Result;
use process_wrap::tokio::{ChildWrapper, CommandWrap, KillOnDrop};
use std::{process::Stdio, time::Duration};
use tokio::{process::Command, time::timeout};
pub type ManagedChild = Box<dyn ChildWrapper>;

pub fn command(tool: &str) -> Command {
    let executable = match tool {
        #[cfg(windows)]
        "npx" => "npx.cmd",
        #[cfg(windows)]
        "npm" => "npm.cmd",
        #[cfg(windows)]
        "pnpm" if windows_shim_exists("pnpm.cmd") => "pnpm.cmd",
        #[cfg(windows)]
        "bun" if windows_shim_exists("bun.cmd") => "bun.cmd",
        _ => tool,
    };
    let mut command = Command::new(executable);
    command
        .kill_on_drop(true)
        .stdin(Stdio::null())
        .env_remove("NATIVECORE_SESSION_TOKEN");
    #[cfg(windows)]
    command.creation_flags(0x08000000); // CREATE_NO_WINDOW
    command
}

#[cfg(windows)]
fn windows_shim_exists(name: &str) -> bool {
    std::env::var_os("PATH")
        .is_some_and(|path| std::env::split_paths(&path).any(|dir| dir.join(name).is_file()))
}

pub async fn output(mut command: Command) -> Result<Vec<u8>> {
    let tool = command
        .as_std()
        .get_program()
        .to_string_lossy()
        .into_owned();
    let output = timeout(Duration::from_secs(12), command.output())
        .await
        .map_err(|_| format!("{tool} timed out."))?
        .map_err(|err| format!("Could not run {tool}: {err}"))?;
    if !output.status.success() {
        let detail = String::from_utf8_lossy(&output.stderr);
        return Err(format!(
            "{tool} exited with {}. {}",
            output.status,
            detail.trim()
        ));
    }
    Ok(output.stdout)
}

pub fn spawn_captured(mut command: Command) -> Result<ManagedChild> {
    command.stdout(Stdio::piped()).stderr(Stdio::piped());
    spawn_managed(command)
}

pub fn spawn_managed(command: Command) -> Result<ManagedChild> {
    let tool = command
        .as_std()
        .get_program()
        .to_string_lossy()
        .into_owned();
    let mut wrapped = CommandWrap::from(command);
    wrapped.wrap(KillOnDrop);
    #[cfg(windows)]
    {
        use process_wrap::tokio::{CreationFlags, JobObject};
        use windows::Win32::System::Threading::CREATE_NO_WINDOW;
        wrapped
            .wrap(CreationFlags(CREATE_NO_WINDOW))
            .wrap(JobObject);
    }
    #[cfg(unix)]
    wrapped.wrap(process_wrap::tokio::ProcessGroup::leader());
    wrapped
        .spawn()
        .map_err(|err| format!("Could not start {tool}: {err}"))
}

pub async fn pipe(
    source: impl tokio::io::AsyncRead + Unpin,
    logs: tokio::sync::broadcast::Sender<String>,
    channel: &str,
    stderr: bool,
) {
    use tokio::io::{AsyncBufReadExt, BufReader};
    let mut reader = BufReader::new(source);
    let mut line = Vec::new();
    while let Ok(size) = reader.read_until(b'\n', &mut line).await {
        if size == 0 {
            break;
        }
        let decoded = String::from_utf8_lossy(&line);
        let text = decoded.trim_end();
        let lower = text.to_ascii_lowercase();
        let priority = if channel == "logcat" {
            text.split_whitespace().nth(4)
        } else {
            None
        };
        let level = match priority {
            Some("E" | "F" | "A") => "error",
            Some("W") => "warn",
            _ if stderr || lower.contains("error") => "error",
            _ if lower.contains("warn") => "warn",
            _ => "info",
        };
        let _ =
            logs.send(serde_json::json!({"channel":channel,"level":level,"text":text}).to_string());
        line.clear();
    }
}
