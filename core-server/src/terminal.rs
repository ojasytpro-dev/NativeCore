use crate::{Result, error};
use portable_pty::{Child, CommandBuilder, MasterPty, PtySize, native_pty_system};
use std::{
    io::{Read, Write},
    path::{Path, PathBuf},
    sync::Mutex,
};

pub struct TerminalSession {
    child: Mutex<Box<dyn Child + Send + Sync>>,
    pub master: Mutex<Box<dyn MasterPty + Send>>,
    pub writer: Mutex<Box<dyn Write + Send>>,
    #[cfg(windows)]
    job: Mutex<Option<std::os::windows::io::OwnedHandle>>,
}

impl TerminalSession {
    pub fn running(&self) -> Result<bool> {
        Ok(self
            .child
            .lock()
            .map_err(error)?
            .try_wait()
            .map_err(error)?
            .is_none())
    }

    pub fn terminate(&self) -> Result<()> {
        #[cfg(windows)]
        self.job.lock().map_err(error)?.take();
        let mut child = self.child.lock().map_err(error)?;
        if child.try_wait().map_err(error)?.is_none() {
            child.kill().map_err(error)?;
            child.wait().map_err(error)?;
        }
        Ok(())
    }
}

impl Drop for TerminalSession {
    fn drop(&mut self) {
        let _ = self.terminate();
    }
}

pub fn dimensions(cols: u16, rows: u16) -> Result<PtySize> {
    if !(1..=1000).contains(&cols) || !(1..=1000).contains(&rows) {
        return Err("Invalid terminal dimensions.".into());
    }
    Ok(PtySize {
        cols,
        rows,
        ..PtySize::default()
    })
}

pub fn open_shell(
    cwd: PathBuf,
    size: PtySize,
    prefer_cmd: bool,
) -> Result<(TerminalSession, Box<dyn Read + Send>)> {
    let pair = native_pty_system().openpty(size).map_err(error)?;
    let reader = pair.master.try_clone_reader().map_err(error)?;
    let writer = pair.master.take_writer().map_err(error)?;
    let command = |program: &Path, args: &[&str]| {
        let mut shell = CommandBuilder::new(program.as_os_str());
        shell.args(args);
        shell.cwd(&cwd);
        shell.env("TERM", "xterm-256color");
        shell.env_remove("NATIVECORE_SESSION_TOKEN");
        shell
    };
    #[cfg(windows)]
    let child = {
        let system = std::env::var_os("SystemRoot").map(PathBuf::from);
        let powershell = system.as_ref().map_or_else(
            || PathBuf::from("powershell.exe"),
            |root| {
                root.join("System32")
                    .join("WindowsPowerShell")
                    .join("v1.0")
                    .join("powershell.exe")
            },
        );
        let cmd = system.as_ref().map_or_else(
            || PathBuf::from("cmd.exe"),
            |root| root.join("System32").join("cmd.exe"),
        );
        if prefer_cmd {
            pair.slave
                .spawn_command(command(&cmd, &[]))
                .map_err(error)?
        } else {
            pair.slave.spawn_command(command(&powershell, &["-NoLogo"])).or_else(|powershell_error| {
            pair.slave.spawn_command(command(&cmd, &[]))
                .map_err(|cmd_error| format!("Could not start PowerShell ({powershell_error}) or cmd.exe ({cmd_error})."))
            })?
        }
    };
    #[cfg(not(windows))]
    let child = {
        let _ = prefer_cmd;
        let shell =
            std::env::var_os("SHELL").map_or_else(|| PathBuf::from("/bin/sh"), PathBuf::from);
        pair.slave
            .spawn_command(command(&shell, &[]))
            .map_err(error)?
    };
    #[cfg(windows)]
    let job = match attach_job(child.as_ref()) {
        Ok(job) => job,
        Err(error) => {
            let mut child = child;
            let _ = child.kill();
            return Err(error);
        }
    };
    Ok((
        TerminalSession {
            child: Mutex::new(child),
            master: Mutex::new(pair.master),
            writer: Mutex::new(writer),
            #[cfg(windows)]
            job: Mutex::new(Some(job)),
        },
        reader,
    ))
}

#[cfg(windows)]
fn attach_job(child: &dyn Child) -> Result<std::os::windows::io::OwnedHandle> {
    use std::os::windows::io::FromRawHandle;
    use windows::Win32::{Foundation::HANDLE, System::JobObjects::*};
    let process = HANDLE(
        child
            .as_raw_handle()
            .ok_or("The shell has no Windows process handle.")?,
    );
    unsafe {
        let job = CreateJobObjectW(None, windows::core::PCWSTR::null()).map_err(error)?;
        let owned = std::os::windows::io::OwnedHandle::from_raw_handle(job.0);
        let mut limits = JOBOBJECT_EXTENDED_LIMIT_INFORMATION::default();
        limits.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        SetInformationJobObject(
            job,
            JobObjectExtendedLimitInformation,
            (&limits as *const JOBOBJECT_EXTENDED_LIMIT_INFORMATION).cast(),
            std::mem::size_of_val(&limits) as u32,
        )
        .map_err(error)?;
        AssignProcessToJobObject(job, process).map_err(error)?;
        Ok(owned)
    }
}
