package dev.nativecore.ide;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Windows smoke check. Does not modify the registry or run project code. */
public final class ToolingDetectionSmoke {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static ToolingDetector.Check find(List<ToolingDetector.Check> checks, String name) {
        return checks.stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
    }

    public static void main(String[] args) throws Exception {
        Map.of("openjdk version \"17.0.19\" 2026-04-21", "17.0.19",
               "java 26.0.1", "26.0.1", "javac 21", "21",
               "Picked up JAVA_TOOL_OPTIONS: -Xmx1g\njava version \"1.8.0_452\"", "1.8.0_452",
               "openjdk 27-ea", "27-ea").forEach((output, expected) ->
            check(ToolingDetector.javaVersion(output).equals(expected), output));
        check(ToolingDetector.javaVersion("tool not found").isEmpty(), "false positive");

        var env = ToolingDetector.environment();
        if (args.length > 0) check(env.get("JAVA_HOME").equalsIgnoreCase(args[0]), "registry JAVA_HOME");
        check(!env.get("PATH").contains("NativeCore-stale-path"), "registry PATH");
        var results = new ToolingDetector(env).scan(args.length > 1 ? List.of(args[1]) : List.of());
        results.forEach(c -> System.out.println(c.name() + " " + c.status()));
        check(find(results, "Watchman").optional(), "Watchman warning");
        check(find(results, "Java / JDK").status().startsWith("Detected (v"), "JDK version");
        if (args.length > 1) check(find(results, "Expo CLI").found(), "local Expo");

        var isolated = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        isolated.putAll(env);
        var temp = Files.createTempDirectory("NativeCore tooling ");
        var npm = Files.createDirectory(temp.resolve("npm"));
        var shim = npm.resolve("expo.cmd");
        try {
            isolated.put("APPDATA", temp.toString());
            isolated.put("PATH", temp.toString());
            isolated.put("ProgramFiles", temp.toString());
            isolated.remove("JAVA_HOME");
            var detector = new ToolingDetector(isolated);
            var empty = detector.scan(List.of());
            check(!find(empty, "Expo CLI").found(), "missing Expo");
            check(!find(empty, "Java / JDK").found(), "missing Java");
            Files.createFile(shim);
            check(find(detector.scan(List.of()), "Expo CLI").found(), "npm global shim");
            isolated.put("APPDATA", temp.resolve("unused").toString());
            isolated.put("PATH", npm.toString());
            check(find(new ToolingDetector(isolated).scan(List.of()), "Expo CLI").found(), "PATH shim");
            for (int i = 2; i < args.length; i++) {
                isolated.put("JAVA_HOME", args[i]);
                var status = find(new ToolingDetector(isolated).scan(List.of()), "Java / JDK");
                check(status.found(), args[i]);
                System.out.println(status.status());
            }
        } finally {
            Files.deleteIfExists(shim);
            Files.delete(npm);
            Files.delete(temp);
        }
    }
}
