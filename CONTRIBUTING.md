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

Install JDK 21 with JNI headers, Rust, Node.js with npm, CMake 3.24 or later, Ninja, a Windows C++20 toolchain, and a matching shared FFmpeg development SDK. Set `JAVA_HOME` to the JDK used to build and set `FFMPEG_ROOT` to the FFmpeg SDK.

```powershell
cmake -S nativecore-engine -B nativecore-engine/build -G Ninja -DCMAKE_BUILD_TYPE=Release "-DFFMPEG_ROOT=$env:FFMPEG_ROOT"
cmake --build nativecore-engine/build
cargo test --locked --manifest-path core-server/Cargo.toml
./gradlew.bat :ide-platform:runNativeCore
```

## Windows release

Use Inno Setup 6.3 or newer in the 6.x series. From the repository root, run

```powershell
powershell -ExecutionPolicy Bypass -File scripts/build-installer.ps1
```

The script builds the native targets, runs Gradle staging, validates the staged
product and regenerates the wizard graphics. Staging downloads a pinned Windows
x64 Node.js archive to `build/`, verifies SHA-256 and includes its license,
npm and npx. The CMake prediction helper ships as `nativecore-engine.exe`.
The JNI device bridge stays a separate DLL.

Use `-SkipStage` to repackage a verified stage after changing installer artwork
or tasks. Use `-IsccPath` for a portable ISCC.exe and `-JdkHome` for a specific
JDK 21. Without ISCC the script runs preflight only and prints the installation
command. The EXE and adjacent SHA-256 file in `dist/` take their version from
the staged `product-info.json`. Installers are unsigned unless signed separately.
After signing, regenerate the checksum over the signed executable.

The default install is per user. Desktop and Explorer integration and the
user PATH entry are preselected. File associations are opt-in. The uninstaller
keeps `%USERPROFILE%\.nativecore` by default, including during silent uninstall.
The versioned IntelliJ profile in AppData is separate and is retained.
The earlier NSIS workflow remains available in `scripts/package-windows.ps1`.

## Local completion predictor

The Windows x64 CMake build fetches hash-pinned ONNX Runtime and nlohmann/json into
the build cache. The CPU runtime selects supported instructions, including AVX2.
Build the native targets before staging with JDK 21. Each trusted project gets a
private helper when the TypeScript service or completion starts. It builds a
bounded, in-memory snapshot of local TS/TSX transitions. Reopen the project to
refresh the snapshot. The distribution includes a 64-unit, two-layer GRU and
3,072-entry vocabulary. Missing or incompatible weights fall back to local statistics.

Completion ranking also uses the last 512 accepted symbol choices in the IDE's
per-project cache. Entries contain truncated SHA-256 hashes of context and label
pairs. Older choices lose half their weight every 64 acceptances. Only an existing
candidate can receive this boost. Inline suggestions use up to 12,288 characters
of the active document to complete state declarations, match TextInput handlers
and continue repeated lines. The editor does not upload project files or retrain
the shared model while you work.

### Reproducing the bundled weights

Use Python 3.12+, CPU PyTorch and ONNX. The training inputs are the official
[React Native 0.81.5 archive](https://codeload.github.com/facebook/react-native/zip/refs/tags/v0.81.5)
and [TypeScript 5.9.3 archive](https://codeload.github.com/microsoft/TypeScript/zip/refs/tags/v5.9.3).
Source licenses are in `nativecore-engine/licenses/*-train.txt`. Use only approved
inputs for retraining because the vocabulary contains source identifiers. Keep
the exported model and vocabulary together.

```powershell
python scripts/train_intellisense_model.py build/react-native-train.zip build/TypeScript-train.zip --out nativecore-engine/models
python scripts/test_intellisense.py --models nativecore-engine/models
.\gradlew.bat :ide-platform:stageNativeCore
```

The trainer also accepts source directories. It scans JS, JSX, TS and TSX,
skipping generated directories, baselines and files over 2 MB. It reserves
approximately 5% of files for evaluation before building the vocabulary.
The bundled run scanned 1,937 React Native and 19,932 TypeScript files, then
sampled 60,000 training windows from each archive for two epochs. Of 6,000
held-out in-vocabulary identifier and keyword targets, 41.35% ranked first and
64.73% ranked in the top eight. These figures measure the GRU alone and exclude
punctuation, unknown symbols and project-specific ranking.

Omit `--models` to test just the fallback. The test uses a temporary workspace
and the same authenticated, newline-delimited JSON connection as the editor.
The helper binds loopback port 49152 or an OS-assigned port if occupied.
It reads a private UUID on stdin, prints its port, and expects the UUID as
36 bytes before replying `ready`. Both `predict_next` and `score_candidates`
accept `context_tokens` or raw `source`. The former accepts `top_k` (default 8)
and returns ranked `items` pairs. The latter accepts `candidate_labels` and
returns a `scores` map. The editor reuses its top predictions for ranking
to stay within a single 15 ms request budget.

The editor smoke check exercises context separation, choice retention, inline
continuations and suppression when the caret is in front of existing code.

```powershell
$stage = Get-Content build/nativecore-platform.path
$cp = "$stage/lib/*;$stage/plugins/ide-platform/lib/*"
javac --release 21 -proc:none -cp $cp -d build ide-platform/smoke/CompletionSmoke.java
java -cp "$cp;build" CompletionSmoke
```

## Pull requests

- Describe the user-visible change, affected modules, and how you verified it.
- Run the nearest build or test for the changed module. For device changes, name the AVD or device and describe the connection, input, and disconnect checks.
- Keep generated bundles, dependency directories, machine-specific paths, and credentials out of the diff.
