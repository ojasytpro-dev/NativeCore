use crate::{Engine, Result, android, error, process};
use std::{
    sync::atomic::{AtomicU32, Ordering},
    time::Duration,
};
use tokio::{
    io::AsyncReadExt,
    net::{TcpListener, TcpStream},
    time::{sleep, timeout},
};
use tokio_util::sync::CancellationToken;

const SERVER: &[u8] = include_bytes!("../../src-tauri/resources/scrcpy-server");
const VERSION: &str = "5.0.1";
static NEXT_ID: AtomicU32 = AtomicU32::new(1);

pub async fn run(
    listener: TcpListener,
    token: &str,
    serial: &str,
    cancel: CancellationToken,
    engine: &Engine,
) -> Result<()> {
    let mut client = tokio::select! {
        _ = cancel.cancelled() => return Ok(()),
        result = timeout(Duration::from_secs(10), authenticate(listener, token)) =>
            result.map_err(|_| "The viewport did not connect to the video socket.")??,
    };
    let id = (std::process::id().rotate_left(12) ^ NEXT_ID.fetch_add(1, Ordering::Relaxed))
        & 0x7fff_ffff;
    let socket = format!("localabstract:scrcpy_{id:08x}");
    let remote = format!("/data/local/tmp/nativecore-scrcpy-{id:08x}.jar");
    let mut jar = tempfile::NamedTempFile::new().map_err(error)?;
    std::io::Write::write_all(&mut jar, SERVER).map_err(error)?;
    let local = crate::workspace::strip_win_prefix(&jar.path().to_string_lossy());
    let mut forward = None;
    let result: Result<()> = async {
        android::args(serial, &["push", &local, &remote]).await?;
        if cancel.is_cancelled() { return Ok(()); }
        let port = android::args(serial, &["forward", "tcp:0", &socket]).await?;
        let port = std::str::from_utf8(&port).map_err(error)?.trim().parse::<u16>().map_err(error)?;
        forward = Some(port);
        if cancel.is_cancelled() { return Ok(()); }
        let mut command = android::for_device(serial)?;
        command.args([
            "shell", &format!("CLASSPATH={remote}"), "app_process", "/", "com.genymobile.scrcpy.Server", VERSION,
            &format!("scid={id:08x}"), "tunnel_forward=true", "video_codec=h264",
            "max_fps=60", "max_size=1440", "video_bit_rate=8000000", "audio=false",
            "control=true", "send_frame_meta=true", "send_device_meta=false",
            "send_stream_meta=false", "send_dummy_byte=true", "cleanup=false", "log_level=warn",
        ]);
        let mut child = process::spawn_captured(command)?;
        let out = child.stdout().take().map(|pipe| tokio::spawn(process::pipe(pipe, engine.logs.clone(), "device", false)));
        let err = child.stderr().take().map(|pipe| tokio::spawn(process::pipe(pipe, engine.logs.clone(), "device", true)));
        let result = tokio::select! {
            _ = cancel.cancelled() => Ok(()),
            status = child.wait() => Err(format!("scrcpy-server exited ({}).", status.map_err(error)?)),
            result = bridge(port, &mut client) => result,
        };
        let _ = child.start_kill();
        let _ = timeout(Duration::from_secs(1), child.wait()).await;
        if let Some(out) = out { out.abort(); }
        if let Some(err) = err { err.abort(); }
        result
    }.await;
    // Always remove this session's forward, even after socket EOF or cancellation.
    let clean = async {
        if let Some(port) = forward {
            let _ = android::args(serial, &["forward", "--remove", &format!("tcp:{port}")]).await;
        }
        let _ = android::args(serial, &["shell", "rm", "-f", &remote]).await;
    };
    let _ = timeout(Duration::from_secs(3), clean).await;
    result
}

async fn authenticate(listener: TcpListener, token: &str) -> Result<TcpStream> {
    loop {
        let (mut client, _) = listener.accept().await.map_err(error)?;
        let mut supplied = [0u8; 64];
        if matches!(
            timeout(Duration::from_millis(750), client.read_exact(&mut supplied)).await,
            Ok(Ok(_))
        ) && supplied == token.as_bytes()
        {
            client.set_nodelay(true).map_err(error)?;
            return Ok(client);
        }
    }
}

async fn bridge(port: u16, client: &mut TcpStream) -> Result<()> {
    let (mut video, mut control) = timeout(Duration::from_secs(15), async {
        let address = ("127.0.0.1", port);
        loop {
            if let Ok(mut video) = TcpStream::connect(address).await {
                let mut marker = [0u8; 1];
                if video.read_exact(&mut marker).await.is_ok() && marker == [0] {
                    let control = TcpStream::connect(address).await.map_err(error)?;
                    control.set_nodelay(true).map_err(error)?;
                    return Ok::<_, String>((video, control));
                }
            }
            sleep(Duration::from_millis(50)).await;
        }
    })
    .await
    .map_err(|_| "scrcpy did not complete its socket handshake.")??;
    let (mut input, mut display) = client.split();
    let (mut replies, mut commands) = control.split();
    let mut sink = tokio::io::sink();
    // Only the handshake has a deadline. The encoder can remain silent
    // indefinitely on a static screen while control is still responsive.
    tokio::select! {
        result = tokio::io::copy(&mut video, &mut display) => {
            result.map_err(error)?;
            Err("Android video socket disconnected.".into())
        }
        result = tokio::io::copy(&mut input, &mut commands) => {
            result.map_err(error)?;
            Ok(())
        }
        result = tokio::io::copy(&mut replies, &mut sink) => {
            result.map_err(error)?;
            Err("Android control socket disconnected.".into())
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::AsyncWriteExt;

    #[tokio::test]
    async fn control_and_video_survive_a_static_screen() -> Result<()> {
        let forwards = TcpListener::bind("127.0.0.1:0").await.map_err(error)?;
        let port = forwards.local_addr().map_err(error)?.port();
        let (received, confirm) = tokio::sync::oneshot::channel();
        let server = tokio::spawn(async move {
            let (mut video, _) = forwards.accept().await.map_err(error)?;
            video.write_all(&[0]).await.map_err(error)?;
            let (mut control, _) = forwards.accept().await.map_err(error)?;
            let mut input = [0u8; 1];
            control.read_exact(&mut input).await.map_err(error)?;
            assert_eq!(input, [42]);
            video.write_all(b"new frame").await.map_err(error)?;
            confirm.await.map_err(error)?;
            Ok::<_, String>(())
        });
        let viewport = TcpListener::bind("127.0.0.1:0").await.map_err(error)?;
        let mut client = TcpStream::connect(viewport.local_addr().map_err(error)?)
            .await
            .map_err(error)?;
        let (mut stream, _) = viewport.accept().await.map_err(error)?;
        let bridge = tokio::spawn(async move { bridge(port, &mut stream).await });
        sleep(Duration::from_millis(3200)).await;
        assert!(!bridge.is_finished(), "static screen stopped the stream");
        client.write_all(&[42]).await.map_err(error)?;
        let mut frame = [0u8; 9];
        timeout(Duration::from_secs(2), client.read_exact(&mut frame))
            .await
            .map_err(error)?
            .map_err(error)?;
        assert_eq!(&frame, b"new frame");
        received
            .send(())
            .map_err(|_| "Test server closed before receiving confirmation")?;
        server.await.map_err(error)??;
        let result = timeout(Duration::from_secs(2), bridge)
            .await
            .map_err(error)?
            .map_err(error)?;
        assert!(
            result.is_err(),
            "closing the scrcpy sockets should report a disconnect"
        );
        Ok(())
    }
}
