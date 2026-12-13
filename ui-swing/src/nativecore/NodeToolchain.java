package nativecore;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Optional;

/** Finds the Windows Node installation used by both scaffolding and the project engine. */
public final class NodeToolchain {
    private static final String NPM_CLI = "node_modules/npm/bin/npm-cli.js";

    private NodeToolchain() { }

    public static Optional<Path> windowsNpmDirectory() {
        if (!System.getProperty("os.name").startsWith("Windows")) return Optional.empty();

        var candidates = new LinkedHashSet<String>();
        for (String entry : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
            candidates.add(entry.replace("\"", "").trim());
        }
        addDirectory(candidates, System.getenv("NVM_SYMLINK"), "");
        addDirectory(candidates, System.getenv("ProgramFiles"), "nodejs");
        addDirectory(candidates, System.getenv("ProgramFiles(x86)"), "nodejs");
        addDirectory(candidates, System.getenv("LOCALAPPDATA"), "Programs/nodejs");
        addDirectory(candidates, System.getProperty("nativecore.home"), "node");

        for (String entry : candidates) {
            try {
                if (entry.isEmpty()) continue;
                Path bin = Path.of(entry);
                if (bin.isAbsolute() && Files.isRegularFile(bin.resolve("node.exe"))
                        && Files.isRegularFile(bin.resolve(NPM_CLI))) return Optional.of(bin);
            } catch (InvalidPathException ignored) {
                // Ignore malformed entries in the inherited environment.
            }
        }
        return Optional.empty();
    }

    private static void addDirectory(LinkedHashSet<String> entries, String base, String relative) {
        if (base != null && !base.isBlank()) entries.add(relative.isEmpty() ? base : base + File.separator + relative);
    }

    public static Path npmCli(Path bin) { return bin.resolve(NPM_CLI); }

    public static void addToPath(ProcessBuilder builder, Path bin) {
        var environment = builder.environment();
        String key = environment.keySet().stream().filter("PATH"::equalsIgnoreCase).findFirst().orElse("Path");
        String original = environment.getOrDefault(key, "");
        environment.put(key, original.isEmpty() ? bin.toString() : bin + File.pathSeparator + original);
    }
}
