use std::{ffi::OsString, path::PathBuf, process::Stdio};

use tokio_util::sync::CancellationToken;

use crate::{Result, process, watch_parent};

pub async fn run(parent: u32, node: OsString, server: PathBuf) -> Result<()> {
    if !server.is_absolute() || !server.is_file() {
        return Err(format!("The bundled TypeScript language server is missing: {}", server.display()));
    }
    let stop = CancellationToken::new();
    watch_parent(parent, stop.clone())?;

    // LSP4IJ talks directly to the child's stdio. Its initialize request carries
    // the project root, which the language server uses before bundled TypeScript.
    let mut command = process::command(node.to_str().ok_or("Invalid Node.js path")?);
    command.arg(server).arg("--stdio")
        .stdin(Stdio::inherit())
        .stdout(Stdio::inherit())
        .stderr(Stdio::inherit());
    let mut child = process::spawn_managed(command)?;
    tokio::select! {
        status = child.wait() => {
            let status = status.map_err(crate::error)?;
            if !status.success() {
                return Err(format!("TypeScript language server exited with {status}."));
            }
        }
        _ = stop.cancelled() => {
            let _ = child.start_kill();
            let _ = child.wait().await;
        }
    }
    Ok(())
}
