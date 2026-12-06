# NativeCore

NativeCore v0.3.0 is a Windows desktop IDE for React Native and Expo. The Swing + FlatLaf workbench starts a local Rust / Axum engine and embeds Android video through a C++20 JNI / JAWT renderer.

[Download the Windows installer](https://github.com/ojasytpro-dev/NativeCore/releases/download/v0.3.0/NativeCore_0.3.0_x64-setup.exe). The installer includes Java, the Rust server, and the native video libraries. Java, Rust, Python, and C++ build tools are unnecessary to launch the installed app. Node.js, project dependencies, and the Android SDK are needed for mobile development.

The project tree, code editor, Metro / Logcat / Terminal console, and Running Devices dock have independent panel geometry. The console opens at 180px. The project header uses a shared cobalt palette for the test workspace.

## Swing workbench and native device engine

`ui-swing/` is the Java 21+ Swing workbench. It uses open-source FlatLaf, FlatLaf Extras for the repo's SVG icons, and RSyntaxTextArea. The dark UI has separate toolbar, project tree, editor tabs, bottom tool windows, status bar, and device dock components. It uses the original NativeCore mark. `nativecore-engine/` is a standalone C++20 JNI library for the docked phone: its worker thread produces demo RGBA frames or decodes live H.264 from the authenticated local stream, copies frames into a direct Java `ByteBuffer`, and forwards touch/key control packets. A bounded native diagnostics queue is polled off the Swing event thread. The Swing viewport uses a Java2D `VolatileImage` where available and keeps the phone aspect ratio.

The Rust/Axum core-server owns ADB discovery, Metro, logcat, terminal processes, and the scrcpy video/control bridge. For Android emulators, the Swing client discovers authenticated EmulatorController registrations and streams RGBA frames directly to JAWT. It discovers AVDs through the SDK emulator tool and can launch them from the device dropdown. Physical devices use the scrcpy / H.264 fallback. Static screens keep their last frame and show an idle status. The native surface is attached only while the workbench and device dock are visible, so it cannot overlay the Welcome screen. The Qt frontend remains available in source.

Build the native library with a **JDK that includes `include/jni.h`**, CMake 3.24+, and a Windows C++20 compiler. Android Studio's bundled runtime may lack JNI headers. For live Android H.264, point `FFMPEG_ROOT` at a development SDK with `libavcodec`, `libavutil`, and `libswscale` headers and libraries for your chosen compiler. Without that SDK, CMake builds a clearly labeled demo framebuffer only.

```powershell
cmake -S nativecore-engine -B nativecore-engine/build -G Ninja "-DFFMPEG_ROOT=C:/sdk/ffmpeg"
cmake --build nativecore-engine/build
cargo build --manifest-path core-server/Cargo.toml
./ui-swing/run.ps1
```

`run.ps1` supports Maven 3.9+ and Java 21+. The primary development entry point is `./gradlew.bat run`. Gradle generates the public Android Emulator protobuf bindings before compiling. The JNI DLL and its compiler / FFmpeg DLLs are staged together. For a Windows installer, build that library with FFmpeg, then run `./scripts/package-windows.ps1 -JdkHome C:/path/to/jdk` with NSIS available. This packages a Java runtime, the Rust server, dependencies, and native libraries into the downloadable installer.

To verify the native buffer independently, compile and run `nativecore-engine/smoke/NativeEngineSmoke.java` against `ui-swing/target/classes` and the built DLL. It asserts that a 390×844 RGBA demo frame arrives and that engine shutdown completes. For live verification, connect an online Android device, open a changing screen, then leave it still; the last frame should remain visible without an idle timeout. Disconnect and reconnect, then close the IDE and confirm the Rust child, Metro, and device socket stop.

## Build the legacy Qt frontend

Use an **x64 Native Tools Command Prompt for Visual Studio 2022** with the C++ desktop workload, CMake 3.24 or newer, Ninja, and Rust with the x64 MSVC target. Install Qt 6.8 or newer for **MSVC 64-bit**, including Widgets, Network, WebSockets, and Multimedia. Use an x64 **shared FFmpeg development SDK** with H.264 and D3D11VA support, the `libavcodec`, `libavutil`, and `libswscale` headers, MSVC-compatible import libraries, and runtime DLLs. An `ffmpeg.exe` download alone is insufficient.

Run the following in PowerShell launched from that developer prompt. Substitute your SDK paths.

```powershell
rustup target add x86_64-pc-windows-msvc
cargo check --locked --manifest-path core-server/Cargo.toml
cargo test --locked --manifest-path core-server/Cargo.toml
cmake -S . -B build-native -G Ninja -DCMAKE_BUILD_TYPE=Release "-DCMAKE_PREFIX_PATH=C:/Qt/6.8.3/msvc2022_64" "-DFFMPEG_ROOT=C:/sdk/ffmpeg"
cmake --build build-native
cmake --install build-native --prefix "$PWD/build-native/stage"
& "$PWD/build-native/stage/NativeCore.exe"
```

If CMake cannot resolve Qt, set `CMAKE_PREFIX_PATH` to the matching Qt kit or set `Qt6_DIR` to its `lib/cmake/Qt6` directory. Set `FFMPEG_ROOT` to the SDK root containing `include`, `lib`, and `bin`. Use a fresh build directory when switching compilers. The staging step copies the Qt runtime and plugins, FFmpeg DLLs, and `core-server.exe` beside the UI. This stage is a development bundle. A distributable v0.2.0 installer still needs to be packaged and tested on clean Windows.

Use Node.js and the workspace's installed dependencies for Metro and Expo. For Android work, use Android SDK Platform-Tools and start an emulator or connect an authorized USB device. The engine discovers ADB through `ANDROID_HOME`, `ANDROID_SDK_ROOT`, the standard Windows SDK directory, or `PATH`.

## Native workspace

- **Open Workspace** selects a directory. Open files from the tree, use **Ctrl+S** to save, and use the **Expo Router** tab to open layouts or launch routes. For dynamic routes or projects without a static `app.json` scheme, enter the complete deep link.
- **Start Metro**, **Stop Metro**, and **Run Android** are in the workspace toolbar. The **Expo** menu provides Cache Reset, Expo Doctor, Clean Prebuild, and Deep Link. Clean Prebuild asks before Expo regenerates native project directories.
- Select an online device and press **Connect** to open its H.264 stream. Click or drag to inject touch, and focus the viewport to forward text and navigation keys. The dock offers Dev Menu, system theme, rotation, APK install, and saving the most recent viewport frame as PNG.
- Metro and Android Logcat stream into the bottom tabs. **Terminal** runs a real PTY with a line input and Ctrl+C. Its output view displays plain text and does not implement full-screen VT applications.
- The viewport first attempts D3D11VA and falls back to software decode when needed. Frames pass through a CPU RGBA conversion before presentation through Qt Multimedia. The status bar reports delivered FPS during screen changes, decoder mode, and idle state. A static screen does not trigger a reconnect.

## Engine API and layout

- `CMakeLists.txt` builds and stages the native shell and the engine.
- `ui-qt/` contains the Qt shell, editor, API client, and viewport.
- `core-server/` contains the Axum engine, workspace access, Android commands, process management, PTY, and scrcpy socket bridge. It reuses the scrcpy server asset already tracked at `src-tauri/resources/scrcpy-server`.
- `src/` and `src-tauri/` retain the v0.1 desktop implementation for existing builds.

The shell passes its PID and a one-launch token to the engine. The engine listens on an ephemeral IPv4 loopback port, prints the port to stdout, and requires `Authorization: Bearer <token>` on HTTP and WebSocket requests. It rejects browser origins. Closing the parent pipe or losing the Windows parent process initiates cleanup.

| Endpoint | Purpose |
| --- | --- |
| `GET /health` | Engine version, Git branch, and Metro state |
| `GET /devices` | Online Android device discovery |
| `POST /workspace` | Select a workspace |
| `GET /workspace/file`, `POST /workspace/file` | Read or atomically save workspace text files |
| `POST /metro/start`, `POST /metro/stop` | Manage Metro |
| `POST /rn/action` | Expo tasks, deep links, logcat, and Android actions |
| `GET /rn/routes` | Expo Router tree for `src/app/` or `app/` |
| `WS /ws/logs` | Metro, logcat, device diagnostics, and PTY output |
| `POST /stream/start`, `POST /stream/stop` | Manage the binary video/control socket |
| `POST /terminal/start`, `POST /terminal/input`, `POST /terminal/resize`, `POST /terminal/stop` | Manage the real PTY |

The binary stream authenticates with the same session token before forwarding scrcpy H.264 access units to the client and encoded control messages to Android. Only connection setup has a deadline. The engine closes the video/control sockets and removes its own ADB forward when the session ends.

### Verify against a device

1. Start an Android emulator or attach an authorized device and confirm it is listed by `adb devices -l`.
2. Connect from **Running Devices** and scroll on Android. Check the FPS and decoder mode in the status bar, then leave the screen still for at least 10 seconds. The last frame should remain visible and the status should show idle.
3. Press **Dev Menu** or tap the viewport to resume activity. Disconnect the device and confirm the dock reports the disconnect, then reconnect.
4. Start Metro and the terminal, close NativeCore, and verify the engine exits and releases its Metro child and per-session ADB forward.

## v0.1 releases

The published v0.1 installers use the legacy desktop shell. See [GitHub Releases](https://github.com/ojasytpro-dev/NativeCore/releases) for those builds.
