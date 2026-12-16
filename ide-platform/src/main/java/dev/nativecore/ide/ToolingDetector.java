package dev.nativecore.ide;

import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.WinReg;
import nativecore.NodeToolchain;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A fresh, read-only snapshot for each Welcome screen scan. Run off the EDT. */
final class ToolingDetector {
    private static final boolean WINDOWS = File.separatorChar == '\\';
    private static final Pattern VARIABLE = Pattern.compile("%([^%]+)%");
    private static final Pattern JAVA_VERSION = Pattern.compile(
        "(?im)^\\s*(?:openjdk|java|javac)\\s+(?:version\\s+)?\"?(\\d+(?:[._]\\d+)*(?:-[a-z]+\\d*)?)");
    private static final String SYSTEM_ENV = "SYSTEM\\CurrentControlSet\\Control\\Session Manager\\Environment";

    record Check(String name, String status, boolean found, boolean optional) {
        Check(String name, boolean found) { this(name, found ? "Detected" : "Not detected", found, false); }
    }

    private final Map<String, String> env;
    private final List<Path> dirs;
    private final Path system;

    ToolingDetector(Map<String, String> env) {
        this.env = env;
        dirs = Arrays.stream(env.getOrDefault("PATH", "").split(Pattern.quote(File.pathSeparator)))
            .map(ToolingDetector::absolute).filter(Objects::nonNull).distinct().toList();
        system = WINDOWS ? Path.of(env.getOrDefault("SystemRoot", "C:\\Windows"), "System32") : null;
    }

    static Map<String, String> environment() {
        if (!WINDOWS) return System.getenv();
        var env = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        env.putAll(System.getenv());
        try {
            for (String key : List.of("JAVA_HOME", "ANDROID_HOME", "ANDROID_SDK_ROOT")) {
                String user = registry(WinReg.HKEY_CURRENT_USER, "Environment", key);
                String value = user.isBlank() ? registry(WinReg.HKEY_LOCAL_MACHINE, SYSTEM_ENV, key) : user;
                if (!value.isBlank()) env.put(key, expand(value, env));
            }
            String machine = registry(WinReg.HKEY_LOCAL_MACHINE, SYSTEM_ENV, "Path");
            String user = registry(WinReg.HKEY_CURRENT_USER, "Environment", "Path");
            if (!machine.isBlank()) env.put("Path", expand(machine, env));
            if (!user.isBlank()) env.put("Path", env.getOrDefault("Path", "") + ";" + expand(user, env));
        } catch (LinkageError unavailable) {
            // A stripped runtime may lack JNA. Keep inherited values available.
        }
        return env;
    }

    private static String registry(WinReg.HKEY hive, String branch, String name) {
        try {
            return Advapi32Util.registryGetStringValue(hive, branch, name);
        } catch (RuntimeException absentOrDenied) {
            return "";
        }
    }

    static String expand(String value, Map<String, String> env) {
        return VARIABLE.matcher(value).replaceAll(m ->
            Matcher.quoteReplacement(env.getOrDefault(m.group(1), m.group())));
    }

    static String javaVersion(String output) {
        Matcher match = JAVA_VERSION.matcher(output);
        return match.find() ? match.group(1) : "";
    }

    private static Path absolute(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            Path path = Path.of(raw.replace("\"", "").strip());
            return path.isAbsolute() ? path : null;
        } catch (InvalidPathException ignored) {
            return null;
        }
    }

    private Path under(String key, String suffix) {
        Path root = absolute(env.get(key));
        return root == null ? null : root.resolve(suffix);
    }

    private static boolean file(Path path) { return path != null && Files.isRegularFile(path); }

    private boolean onPath(String name) {
        return dirs.stream().anyMatch(dir -> WINDOWS
            ? file(dir.resolve(name + ".exe")) || file(dir.resolve(name + ".cmd"))
            : Files.isExecutable(dir.resolve(name)));
    }

    private String run(Path binary, String... args) {
        if (!file(binary)) return "";
        var command = new ArrayList<String>();
        command.add(binary.toString());
        Collections.addAll(command, args);
        var builder = new ProcessBuilder(command).directory(binary.getParent().toFile()).redirectErrorStream(true);
        builder.environment().putAll(env);
        try {
            Process process = builder.start();
            try {
                if (!process.waitFor(4, TimeUnit.SECONDS)) return "";
                try (var output = process.inputReader()) {
                    return output.lines().collect(java.util.stream.Collectors.joining("\n"));
                }
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
        } catch (IOException | SecurityException ignored) {
            return "";
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return "";
        }
    }

    private List<Path> where(String tool) {
        if (!WINDOWS) return List.of();
        return run(system.resolve("where.exe"), tool).lines().map(ToolingDetector::absolute)
            .filter(ToolingDetector::file).toList();
    }

    private void addJava(Set<Path> tools, Path bin) {
        if (bin == null) return;
        for (String name : List.of("java", "javac")) {
            Path tool = bin.resolve(WINDOWS ? name + ".exe" : name);
            if (file(tool)) tools.add(tool);
        }
    }

    private Check javaCheck() {
        Set<Path> tools = new LinkedHashSet<>();
        addJava(tools, under("JAVA_HOME", "bin"));
        for (String tool : List.of("java", "javac")) {
            where(tool).stream().filter(p -> p.getFileName().toString().equalsIgnoreCase(tool + ".exe"))
                .forEach(tools::add);
        }
        dirs.forEach(dir -> addJava(tools, dir));
        if (WINDOWS) {
            for (String vendor : List.of("Java", "Eclipse Adoptium", "Microsoft")) {
                Path base = under("ProgramFiles", vendor);
                if (base == null || !Files.isDirectory(base)) continue;
                try (var entries = Files.list(base)) {
                    entries.filter(dir -> !vendor.equals("Microsoft") ||
                            dir.getFileName().toString().toLowerCase(Locale.ROOT).startsWith("jdk-"))
                        .sorted(Comparator.reverseOrder()).forEach(dir -> addJava(tools, dir.resolve("bin")));
                } catch (IOException | SecurityException ignored) { }
            }
            addJava(tools, under("ProgramFiles", "Android/Android Studio/jbr/bin"));
        }
        for (Path tool : tools) {
            String version = javaVersion(run(tool, "-version"));
            if (!version.isEmpty()) return new Check("Java / JDK", "Detected (v" + version + ")", true, false);
        }
        return new Check("Java / JDK", false);
    }

    private boolean expo(List<String> projects) {
        if (where("expo").stream().anyMatch(p -> p.getFileName().toString().matches("(?i)expo\\.(cmd|exe|bat)"))
                || onPath("expo") || WINDOWS && file(under("APPDATA", "npm/expo.cmd"))) return true;
        // Check the same local binaries npx resolves without executing code from recent projects.
        for (String project : projects) {
            Path root = absolute(project);
            if (root == null) continue;
            Path modules = root.resolve("node_modules");
            if (file(modules.resolve(WINDOWS ? ".bin/expo.cmd" : ".bin/expo")) ||
                file(modules.resolve("expo/bin/cli")) || file(modules.resolve("@expo/cli/build/bin/cli"))) return true;
        }
        return false;
    }

    List<Check> scan(List<String> projects) {
        boolean sdk = Arrays.asList(under("ANDROID_HOME", "platform-tools"), under("ANDROID_SDK_ROOT", "platform-tools"),
                under("LOCALAPPDATA", "Android/Sdk/platform-tools")).stream()
            .anyMatch(dir -> dir != null && Files.isDirectory(dir));
        return List.of(
            new Check("Node.js", onPath("node") || NodeToolchain.windowsNpmDirectory().isPresent()),
            WINDOWS ? new Check("Watchman", "Optional (Not required on Windows)", false, true)
                    : new Check("Watchman", onPath("watchman")),
            new Check("Android SDK / ADB", sdk || onPath("adb")),
            javaCheck(),
            new Check("Expo CLI", expo(projects)));
    }
}
