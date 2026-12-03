# NativeCore

NativeCore is a Windows desktop IDE for React Native and Expo. It brings a Monaco editor, a project explorer, Metro, a native terminal, and an Android device dock into one workspace.

## Run from source

Install [Node.js](https://nodejs.org/) 24 or newer, [Rust](https://rustup.rs/) with the MSVC toolchain, and the Windows [Tauri prerequisites](https://v2.tauri.app/start/prerequisites/). Android features also require Android SDK Platform-Tools. Install the Android Emulator and create an AVD if you want to test without a physical device.

```powershell
npm ci
npm run tauri -- dev
```

Open a React Native or Expo project from the Launchpad. NativeCore can discover ADB through the SDK environment or PATH. If needed, set the SDK location under **Settings > React Native & Expo**.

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
