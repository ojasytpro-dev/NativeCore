# Contributing to NativeCore

Use the [NativeCore repository](https://github.com/ojasytpro-dev/NativeCore) for pull requests and issues.

## Module layout

- `ide-platform/` contains the current IntelliJ Platform product, React Native editor integration, Launchpad, and project wizard.
- `nativecore-engine/` contains the C++20 JNI device bridge, native viewport rendering, and Android emulator management.
- `core-server/` contains the Rust/Axum workspace engine, Metro and terminal lifecycle, language services, ADB, and the scrcpy bridge.
- `ui-swing/` contains shared JVM UI and bridge code and the legacy standalone Swing entry point.
- `ui-qt/` retains the legacy Qt desktop shell.
- `src-tauri/` and `src/` retain the legacy Tauri and web shell. The scrcpy server asset under `src-tauri/resources/` is also used by the current Rust engine.

## Build on Windows

Install a JDK 21 or later with JNI headers, Rust, Node.js with npm, CMake 3.24 or later, Ninja, a Windows C++20 toolchain, and a matching shared FFmpeg development SDK. Set `JAVA_HOME` to the JDK used to build and set `FFMPEG_ROOT` to the FFmpeg SDK. Use NSIS for the installer.

```powershell
cmake -S nativecore-engine -B nativecore-engine/build -G Ninja -DCMAKE_BUILD_TYPE=Release "-DFFMPEG_ROOT=$env:FFMPEG_ROOT"
cmake --build nativecore-engine/build
cargo test --locked --manifest-path core-server/Cargo.toml
./gradlew.bat :ide-platform:runNativeCore
```

To build a Windows installer, run `./scripts/package-windows.ps1 -Version 3.0.3 -OutputDirectory dist`. Supply `-Makensis` if NSIS is installed outside the locations the script searches.

## Pull requests

- Describe the user-visible change, affected modules, and how you verified it.
- Run the nearest build or test for the changed module. For device changes, name the AVD or device and describe the connection, input, and disconnect checks.
- Keep generated bundles, dependency directories, machine-specific paths, and credentials out of the diff.
