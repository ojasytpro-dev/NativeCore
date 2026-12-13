# NativeCore

NativeCore v3.0.6 is a Windows x64 IDE for React Native and Expo built on the open-source IntelliJ Platform. [Download v3.0.6](https://github.com/ojasytpro-dev/NativeCore/releases/tag/v3.0.6).

The Windows installer includes the Java runtime, Node.js with npm, the Rust and C++ engines, and native video libraries. After installing with PATH integration, open a new terminal and run `nativecore .` or `nativecore src/App.tsx`. Install your project's dependencies before development. Android builds also require the Android SDK and a JDK compatible with the project's Gradle configuration.

## React Native workspace

- **Launchpad** filters recent projects and shows their framework and last-opened time. Open a folder, clone a repository, or check the installed SDK and tools.
- **New Project** scaffolds Expo Empty App, Tabs, Drawer + Stack, NativeWind, Web + Mobile, Bare React Native, and a React Native library with an Expo example. It installs dependencies using the chosen package manager and opens the generated workspace. App templates preselect the Android run configuration.
- **Editor** includes TypeScript and JSX highlighting, LSP completions, inline hex and RGB(A) swatches, Tailwind color previews in configured projects, and entry-point gutter actions. Open the **React Native Component Inspector** to browse the JSX hierarchy beside the running device.
- **Metro** shows workspace-specific bundler state in the status bar. Click it to toggle the console. **Start Metro** can reuse a server for the same project, and **Reload JS** uses the Expo message socket on Expo projects.
- **Running Devices** discovers SDK AVDs and ADB devices. The embedded viewport supports touch and keyboard input, Android navigation controls, screenshots, and device rotation. Emulators use authenticated EmulatorController streaming when available. Other Android devices use scrcpy over ADB.

## Build and contribute

TypeScript and JavaScript IntelliSense requires Node.js 20 or later. NativeCore uses the workspace's TypeScript version when available and ships a fallback compiler. Install the project's dependencies for React Native and Expo package types. The editor provides completions with auto-imports, hover, parameter info (`Ctrl+P`), go to definition, and diagnostics in `.ts`, `.tsx`, `.js`, and `.jsx`. JavaScript files outside a configured project use inferred projects with JavaScript checking enabled.

See [CONTRIBUTING.md](CONTRIBUTING.md) for source layout, Windows build steps, and verification. Report issues in the [NativeCore repository](https://github.com/ojasytpro-dev/NativeCore/issues).
