package dev.nativecore.ide;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.util.CachedValue;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import nativecore.Json;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

enum ReactNativeWorkspace {
    OTHER, REACT_NATIVE, EXPO, EXPO_ROUTER;

    private static final Key<CachedValue<ReactNativeWorkspace>> PROFILE = Key.create("nativecore.workspace.profile");

    boolean isMobile() { return this != OTHER; }
    boolean isExpo() { return this == EXPO || this == EXPO_ROUTER; }

    static ReactNativeWorkspace of(Project project) {
        String base = project.getBasePath();
        if (base == null || project.isDisposed()) return OTHER;
        return CachedValuesManager.getManager(project).getCachedValue(project, PROFILE, () -> {
            var root = LocalFileSystem.getInstance().findFileByNioFile(Path.of(base));
            var manifest = root == null ? null : root.findChild("package.json");
            var structure = VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS;
            ReactNativeWorkspace workspace = detect(Path.of(base));
            return manifest == null
                ? CachedValueProvider.Result.create(workspace, structure)
                : CachedValueProvider.Result.create(workspace, manifest, structure);
        }, false);
    }

    static ReactNativeWorkspace detect(Path directory) {
        Path manifest = directory.resolve("package.json");
        try {
            if (!Files.isRegularFile(manifest) || Files.size(manifest) > 1024 * 1024) return OTHER;
            var data = Json.object(Json.parse(Files.readString(manifest)));
            boolean expo = false;
            boolean router = false;
            boolean reactNative = false;
            for (String section : List.of("dependencies", "devDependencies", "peerDependencies")) {
                var dependencies = Json.object(data.get(section));
                expo |= dependencies.containsKey("expo");
                router |= dependencies.containsKey("expo-router");
                reactNative |= dependencies.containsKey("react-native");
            }
            if (expo) return router ? EXPO_ROUTER : EXPO;
            return reactNative ? REACT_NATIVE : OTHER;
        } catch (IOException | IllegalArgumentException ignored) {
            return OTHER;
        }
    }
}
