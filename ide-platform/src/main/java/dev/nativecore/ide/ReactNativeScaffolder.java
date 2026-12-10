package dev.nativecore.ide;

import com.intellij.openapi.progress.ProgressIndicator;
import nativecore.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static dev.nativecore.ide.NewReactNativeProjectAction.Template;
import static dev.nativecore.ide.NewReactNativeProjectAction.runTool;

final class ReactNativeScaffolder {
    record Settings(Template template, String name, String packageId, boolean typescript, String manager, String minSdk) {}

    static void create(Path parent, Settings settings, ProgressIndicator progress) throws IOException {
        var template = settings.template();
        var root = parent.resolve(settings.name());
        if (!settings.manager().equals("npm")) {
            runTool(parent, settings.manager(), List.of("--version"), progress, "Checking " + settings.manager());
        }
        if (template == Template.LIBRARY) {
            createLibrary(root, settings, progress);
            return;
        }
        var command = new ArrayList<>(List.of("exec", "--yes", "--"));
        if (template == Template.COMMUNITY) {
            command.addAll(List.of("@react-native-community/cli@latest", "init", settings.name(), "--skip-install",
                "--package-name", settings.packageId()));
        } else {
            String starter = template == Template.EMPTY || template == Template.WEB || template == Template.DRAWER
                ? (settings.typescript() ? "blank-typescript" : "blank") : template.expoTemplate;
            command.addAll(List.of("create-expo-app@latest", settings.name(), "--template", starter, "--yes", "--no-install"));
        }
        runTool(parent, "npm", command, progress, "Scaffolding " + template.label);

        runTool(root, settings.manager(), List.of("install"), progress, "Installing dependencies");
        if (template.isExpo()) {
            if (template == Template.WEB) {
                expoInstall(root, settings.manager(), List.of("react-dom", "react-native-web", "@expo/metro-runtime"), progress);
            } else if (template == Template.DRAWER) {
                configureDrawer(root, settings, progress);
            } else if (template == Template.NATIVEWIND) {
                NewReactNativeProjectAction.configureNativeWind(root, settings.manager(), progress);
            }
            configureExpo(root, settings, progress);
        } else if (template == Template.COMMUNITY && hasMinSdk(settings)) {
            Path gradle = root.resolve("android/build.gradle");
            String source = Files.readString(gradle);
            var version = java.util.regex.Pattern.compile("(minSdkVersion\\s*=\\s*)(\\d+)").matcher(source);
            if (!version.find()) throw new IOException("The generated Android project uses an unsupported minimum SDK setting.");
            if (Integer.parseInt(settings.minSdk()) < Integer.parseInt(version.group(2))) {
                throw new IOException("This React Native version requires Android SDK " + version.group(2) + " or later.");
            }
            Files.writeString(gradle, source.substring(0, version.start(2)) + settings.minSdk() + source.substring(version.end(2)));
        }
    }

    private static void createLibrary(Path root, Settings settings, ProgressIndicator progress) throws IOException {
        Files.createDirectory(root);
        Files.createDirectory(root.resolve("src"));
        writeJson(root.resolve("package.json"), java.util.Map.of(
            "name", settings.name(), "version", "0.1.0", "main", "./src/index.ts",
            "types", "./src/index.ts", "files", List.of("src"),
            "peerDependencies", java.util.Map.of("react-native", "*")));
        Files.writeString(root.resolve("src/index.ts"), "export { View as LibraryView } from 'react-native';\n");
        runTool(root, "npm", List.of("exec", "--yes", "--", "create-expo-app@latest", "example",
            "--template", "blank-typescript", "--yes", "--no-install"), progress, "Creating the library example");
        Path example = root.resolve("example");
        Path file = example.resolve("package.json");
        var exampleManifest = new LinkedHashMap<>(Json.object(Json.parse(Files.readString(file))));
        var dependencies = new LinkedHashMap<>(Json.object(exampleManifest.get("dependencies")));
        dependencies.put(settings.name(), "file:..");
        exampleManifest.put("dependencies", dependencies);
        writeJson(file, exampleManifest);
        Files.writeString(example.resolve("App.tsx"), """
            import { Text } from 'react-native';
            import { LibraryView } from '%s';

            export default function App() {
              return <LibraryView style={{ flex: 1, justifyContent: 'center', alignItems: 'center' }}><Text>Library example</Text></LibraryView>;
            }
            """.formatted(settings.name()));
        runTool(example, settings.manager(), List.of("install"), progress, "Installing example dependencies");
    }

    private static void configureExpo(Path root, Settings settings, ProgressIndicator progress) throws IOException {
        Path file = root.resolve("app.json");
        var manifest = new LinkedHashMap<>(Json.object(Json.parse(Files.readString(file))));
        var expo = new LinkedHashMap<>(Json.object(manifest.get("expo")));
        for (var platform : List.of("android", "ios")) {
            var values = new LinkedHashMap<>(Json.object(expo.get(platform)));
            values.put(platform.equals("android") ? "package" : "bundleIdentifier", settings.packageId());
            expo.put(platform, values);
        }
        if (hasMinSdk(settings)) {
            expoInstall(root, settings.manager(), List.of("expo-build-properties"), progress);
            var plugins = new ArrayList<Object>(Json.array(expo.get("plugins")));
            plugins.add(List.of("expo-build-properties",
                java.util.Map.of("android", java.util.Map.of("minSdkVersion", Integer.parseInt(settings.minSdk())))));
            expo.put("plugins", plugins);
        }
        manifest.put("expo", expo);
        writeJson(file, manifest);
    }

    private static void configureDrawer(Path root, Settings settings, ProgressIndicator progress) throws IOException {
        Path file = root.resolve("package.json");
        var pkg = new LinkedHashMap<>(Json.object(Json.parse(Files.readString(file))));
        pkg.put("main", "expo-router/entry");
        writeJson(file, pkg);
        expoInstall(root, settings.manager(), List.of("expo-router", "expo-linking", "expo-constants",
            "react-native-safe-area-context", "react-native-screens", "@react-navigation/drawer",
            "react-native-gesture-handler", "react-native-reanimated", "react-native-worklets"), progress);
        String extension = settings.typescript() ? ".tsx" : ".jsx";
        Path app = root.resolve("app");
        Path screens = app.resolve("(main)");
        Files.createDirectories(screens);
        Files.writeString(app.resolve("_layout" + extension), """
            import { Drawer } from 'expo-router/drawer';
            import { GestureHandlerRootView } from 'react-native-gesture-handler';

            export default function RootLayout() {
              return (
                <GestureHandlerRootView style={{ flex: 1 }}>
                  <Drawer>
                    <Drawer.Screen name="(main)" options={{ title: 'Home' }} />
                  </Drawer>
                </GestureHandlerRootView>
              );
            }
            """);
        Files.writeString(screens.resolve("_layout" + extension), """
            import { Stack } from 'expo-router';

            export default function MainLayout() {
              return <Stack screenOptions={{ headerShown: false }} />;
            }
            """);
        Files.writeString(screens.resolve("index" + extension), """
            import { Text, View } from 'react-native';

            export default function HomeScreen() {
              return <View style={{ flex: 1, alignItems: 'center', justifyContent: 'center' }}><Text>Home</Text></View>;
            }
            """);
    }

    private static boolean hasMinSdk(Settings settings) { return !settings.minSdk().equals("Template default"); }

    private static void writeJson(Path file, Object value) throws IOException {
        Files.writeString(file, Json.stringify(value) + "\n");
    }

    static void expoInstall(Path root, String manager, List<String> packages, ProgressIndicator progress) throws IOException {
        var args = new ArrayList<>(List.of("exec", "--", "expo", "install", "--" + manager));
        args.addAll(packages);
        runTool(root, "npm", args, progress, "Installing Expo-compatible dependencies");
    }

    static void add(Path root, String manager, List<String> packages, ProgressIndicator progress) throws IOException {
        var args = new ArrayList<>(List.of(manager.equals("npm") ? "install" : "add"));
        args.addAll(packages);
        runTool(root, manager, args, progress, "Installing " + packages.get(0));
    }
}
