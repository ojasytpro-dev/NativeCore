# NativeCore

NativeCore is a Windows desktop IDE for React Native and Expo. It brings a Monaco editor, a project explorer, Metro, a native terminal, and an Android device dock into one workspace.

## Install on Windows

Download the x64 setup executable from [GitHub Releases](https://github.com/ojasytpro-dev/NativeCore/releases/latest) and run it. The installer includes the Microsoft Edge WebView2 runtime and installs it when Windows needs it. Launch NativeCore from the Start menu.

Rust, Python, Node.js, and Visual Studio Build Tools are unnecessary for installing or opening NativeCore. To start Metro or run Expo and React Native project commands, install Node.js and the project's dependencies. For device and emulator work, set up Android SDK Platform-Tools and an Android device or AVD. Java and Gradle are needed for native Android builds.

## Run from source

Install [Node.js](https://nodejs.org/) 24 or newer, [Rust](https://rustup.rs/) with the MSVC toolchain, and the Windows [Tauri prerequisites](https://v2.tauri.app/start/prerequisites/). Android features also require Android SDK Platform-Tools. Install the Android Emulator and create an AVD if you want to test without a physical device.

```powershell
npm ci
npm run tauri -- dev
```

Open a React Native or Expo project from the Launchpad. NativeCore can discover ADB through the SDK environment or PATH. If needed, set the SDK location under **Settings > React Native & Expo**.

## React Native workflow

1. Create an Expo project from Launchpad or open an existing Expo or React Native CLI project.
2. Choose an Android target and press **Run**. For Expo Web, open **Running Devices > Web Frame** and start the preview.
3. Use **NPM Scripts** or **Search Everywhere** to check Expo dependencies, type-check a TypeScript project, export Expo Web to `dist/`, or build and install an Expo Android development app on the selected device.
4. Inspect Metro and Android Logcat output in the bottom dock. Use the integrated terminal for custom project commands.

Android development builds require the project's Java, Android SDK, and Gradle prerequisites. Expo Go can open projects that use its supported native modules. Projects with additional native modules need a development build. Use Xcode on macOS or an external build service for iOS builds.
## Repository layout

- `src/` contains the React application, Monaco integration, and typed Tauri bridge.
- `src-tauri/` contains the Rust commands for files, Metro, terminal, and Android devices, plus the desktop configuration and bundled assets.
- `public/` contains browser-served assets.
- [DESIGN-TOKENS.md](DESIGN-TOKENS.md) describes the shared themes and UI tokens.

## Checks

```powershell
npm run build
cargo check --manifest-path src-tauri/Cargo.toml
```

For the Android dock, check that a connected device renders while scrolling, stays connected on a static screen, and can refresh and reconnect after a disconnect. The stream badge tooltip reports the capture source and decoded and rendered FPS.

See [LICENSE](LICENSE) for licensing terms.
