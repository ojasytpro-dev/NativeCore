# Third-party notices

NativeCore includes the following open-source components. Their licenses also accompany their source files, dependency JARs, or the bundled Java runtime.

- FlatLaf and FlatLaf Extras, FormDev Software, Apache License 2.0.
- RSyntaxTextArea, Robert Futrell, BSD 3-Clause License.
- gRPC Java and Protocol Buffers, their respective contributors, Apache License 2.0 and BSD 3-Clause licenses.
- Android Emulator controller protobuf, The Android Open Source Project, Apache License 2.0.
- IntelliJ Community theme resources and UI rendering, Copyright 2000–2026 JetBrains s.r.o. and contributors, Apache License 2.0. Source revision `b59090240d7d1f187faeb625d08e58a1e4c6ec4a`. The Apache license is included in NativeCore.jar at `META-INF/LICENSE-intellij-header.txt`.
  - `platform/platform-resources/src/themes/islands/ManyIslandsDark.theme.json` and `IslandSchemeDark.xml` are copied into `ui-swing/resources/themes/` with their upstream values. `NativeCoreTheme` resolves aliases, preserves RGBA alpha, and maps the theme and editor scheme to FlatLaf and RSyntaxTextArea.
  - `platform/platform-impl/src/com/intellij/openapi/application/impl/islands/IslandsGradientPainter.kt`, `platform/platform-impl/src/com/intellij/ide/ProjectWindowCustomizerService.kt`, and `platform/util/ui/src/com/intellij/ui/ColorUtil.java` are adapted in `ProjectHeaderTint.java`. The standard frame-gradient branch retains upstream dimensions, squared-RGB blending, vertical fade, error diffusion, and inactive opacity. NativeCore supplies its workspace identity and Swing graphics scale instead of IntelliJ platform services.
  - `platform/platform-impl/src/com/intellij/openapi/application/impl/islands/IslandsTabPainter.kt` and `platform/util/ui/src/com/intellij/util/ui/JBUI.java` are adapted in `IslandsTabPainter.java` for NativeCore's top-position, non-compact tabs without custom file colors. The original geometry and color-state selection are retained, and Java2D replaces IntelliJ's RectanglePainter2D.
  - Island geometry, tool-window stripes, tree rows, control colors, and inactive opacity use the upstream theme keys. NativeCore retains its branding, workspace actions, and backend integrations.
- Inter and JetBrains Mono, SIL Open Font License 1.1. License texts are included with the fonts in NativeCore.jar.
- scrcpy server, Genymobile and contributors, Apache License 2.0. Source is available at https://github.com/Genymobile/scrcpy.
- FFmpeg shared libraries, FFmpeg contributors, LGPL 2.1 or later. NativeCore dynamically links these libraries. FFmpeg source and build configuration are available at https://github.com/BtbN/FFmpeg-Builds and https://ffmpeg.org. The libraries can be replaced with ABI-compatible builds.
- MinGW-w64 and GNU compiler runtime libraries, their respective contributors, including the GCC Runtime Library Exception. Source is available at https://www.mingw-w64.org and https://gcc.gnu.org.
- The bundled OpenJDK runtime includes its own license and notices in the runtime legal directory.

- Tailwind CSS Language Server, Tailwind Labs and contributors, MIT. The bundled license and third-party notices are included with the server. Source: https://github.com/tailwindlabs/tailwindcss-intellisense
- TypeScript, Microsoft and contributors, Apache-2.0. The package includes its license and third-party notices. Source: https://github.com/microsoft/TypeScript
- vtsls language server and language service, yioneko and contributors, MIT. Source: https://github.com/yioneko/vtsls
