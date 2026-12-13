package dev.nativecore.ide;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.extensions.PluginId;
import java.nio.file.Files;
import java.nio.file.Path;

final class NativeCorePaths {
    private NativeCorePaths() { }

    static Path engine() {
        String explicit = System.getProperty("nativecore.engine", "");
        if (!explicit.isBlank() && Files.isRegularFile(Path.of(explicit))) return Path.of(explicit).toAbsolutePath();
        var plugin = PluginManagerCore.getPlugin(PluginId.getId("dev.nativecore.ide"));
        if (plugin == null) throw new IllegalStateException("NativeCore plugin is unavailable");
        String executable = System.getProperty("os.name").startsWith("Windows") ? "core-server.exe" : "core-server";
        Path nativeDirectory = plugin.getPluginPath().resolve("native");
        Path binary = nativeDirectory.resolve(executable);
        if (!Files.isRegularFile(binary)) throw new IllegalStateException("NativeCore engine is missing from " + nativeDirectory);
        return binary;
    }

    static String languageServerNode() {
        Path bundled = engine().resolveSibling("node").resolve("node.exe");
        if (Files.isRegularFile(bundled)) return bundled.toString();
        return nativecore.NodeToolchain.windowsNpmDirectory()
            .map(bin -> bin.resolve("node.exe").toString()).orElse("node");
    }

    static void configure() {
        Path engine = engine();
        System.setProperty("nativecore.engine", engine.toString());
        System.setProperty("nativecore.home", engine.getParent().toString());
        if (System.getProperty("nativecore.library", "").isBlank()) {
            for (String name : new String[]{"libnativecore_engine.dll", "nativecore_engine.dll", "libnativecore_engine.so", "libnativecore_engine.dylib"}) {
                Path library = engine.getParent().resolve(name);
                if (Files.isRegularFile(library)) { System.setProperty("nativecore.library", library.toString()); break; }
            }
        }
    }
}
