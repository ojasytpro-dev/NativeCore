package nativecore;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Android SDK tools, documented emulator registrations, and processes started by this IDE. */
final class AndroidEmulators implements AutoCloseable {
    record Endpoint(int port, String token) {
        @Override public String toString() { return "EmulatorController on loopback port " + port; }
    }
    private final List<Process> owned = new CopyOnWriteArrayList<>();
    private volatile boolean closed;
    private final Consumer<String> log;

    AndroidEmulators(Consumer<String> log) { this.log = log; }

    static Path tool(String name, String folder) throws IOException {
        String binary = name + (System.getProperty("os.name").toLowerCase().contains("win") ? ".exe" : "");
        LinkedHashSet<Path> roots = new LinkedHashSet<>();
        for (String key : List.of("ANDROID_HOME", "ANDROID_SDK_ROOT")) {
            String value = System.getenv(key);
            if (value != null && !value.isBlank()) roots.add(Path.of(value));
        }
        String local = System.getenv("LOCALAPPDATA");
        if (local != null) roots.add(Path.of(local, "Android", "Sdk"));
        roots.add(Path.of(System.getProperty("user.home"), "Library", "Android", "sdk"));
        roots.add(Path.of(System.getProperty("user.home"), "Android", "Sdk"));
        for (Path root : roots) {
            Path candidate = root.resolve(folder).resolve(binary);
            if (Files.isRegularFile(candidate)) return candidate;
        }
        for (String entry : System.getenv().getOrDefault("PATH", "").split(java.io.File.pathSeparator)) {
            Path candidate = Path.of(entry).resolve(binary);
            if (Files.isRegularFile(candidate)) return candidate;
        }
        throw new IOException("Android SDK tool " + binary + " was not found. Set ANDROID_HOME to the SDK folder.");
    }

    List<String> avds() throws IOException {
        return output(List.of(tool("emulator", "emulator").toString(), "-list-avds")).lines()
            .map(String::trim).filter(s -> !s.isEmpty() && !s.startsWith("INFO")).distinct().toList();
    }

    static Optional<Endpoint> endpoint(String serial) {
        if (!serial.matches("emulator-[0-9]+")) return Optional.empty();
        String consolePort = serial.substring("emulator-".length());
        LinkedHashSet<Path> roots = new LinkedHashSet<>();
        roots.add(Path.of(System.getProperty("java.io.tmpdir"), "avd", "running"));
        for (String key : List.of("TMPDIR", "XDG_RUNTIME_DIR", "LOCALAPPDATA")) {
            String root = System.getenv(key);
            if (root != null) roots.add(Path.of(root, key.equals("LOCALAPPDATA") ? "Temp/avd/running" : "avd/running"));
        }
        for (Path root : roots) {
            if (!Files.isDirectory(root)) continue;
            try (var files = Files.list(root)) {
                for (Path file : files.filter(p -> p.getFileName().toString().matches("pid_[0-9]+\\.ini")).toList()) {
                    try {
                        long pid = Long.parseLong(file.getFileName().toString().replaceAll("[^0-9]", ""));
                        if (!ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false) || Files.size(file) > 65536) continue;
                        var values = new java.util.HashMap<String, String>();
                        for (String line : Files.readAllLines(file)) {
                            int split = line.indexOf('=');
                            if (split > 0) values.put(line.substring(0, split).trim(), line.substring(split + 1).trim());
                        }
                        if (!consolePort.equals(values.get("port.serial"))) continue;
                        int port = Integer.parseInt(values.getOrDefault("grpc.port", "0"));
                        String token = values.getOrDefault("grpc.token", "");
                        if (port > 0 && port <= 65535 && !token.isBlank()) return Optional.of(new Endpoint(port, token));
                    } catch (IOException | RuntimeException ignored) { /* stale registration */ }
                }
            } catch (IOException ignored) { /* try the next platform directory */ }
        }
        return Optional.empty();
    }

    String launch(String name) throws IOException {
        if (closed) throw new IOException("NativeCore is closing.");
        if (!avds().contains(name)) throw new IOException("Unknown Android virtual device: " + name);
        String existing = findAvd(name);
        if (existing != null) return existing;
        int port;
        try (ServerSocket socket = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            port = socket.getLocalPort();
        }
        var args = new ArrayList<>(List.of(tool("emulator", "emulator").toString(), "-avd", name,
            "-grpc", Integer.toString(port), "-grpc-use-token", "-gpu", "host", "-no-boot-anim",
            "-no-audio", "-cores", "4", "-memory", "2048", "-netfast", "-qt-hide-window"));
        Process process = new ProcessBuilder(args).redirectErrorStream(true).start();
        owned.add(process);
        if (closed) { process.destroy(); throw new IOException("NativeCore is closing."); }
        Thread reader = new Thread(() -> {
            try (var lines = process.inputReader(StandardCharsets.UTF_8)) {
                String line;
                while ((line = lines.readLine()) != null) {
                    // Some emulator versions print credentials in startup output.
                    if (!line.toLowerCase().matches(".*(token|bearer|jwk|secret).*")) log.accept(line);
                }
            } catch (IOException ignored) { }
        }, "nativecore-avd-output");
        reader.setDaemon(true);
        reader.start();
        long deadline = System.nanoTime() + Duration.ofMinutes(3).toNanos();
        while (!closed && System.nanoTime() < deadline) {
            if (!process.isAlive()) throw new IOException("Android emulator exited with code " + process.exitValue() + ". See Device Logcat.");
            String serial = findAvd(name);
            if (serial != null) {
                String boot = output(List.of(tool("adb", "platform-tools").toString(), "-s", serial,
                    "shell", "getprop", "sys.boot_completed")).trim();
                if (boot.equals("1")) return serial;
            }
            try { Thread.sleep(1000); }
            catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IOException("AVD launch interrupted.", ex); }
        }
        process.destroy();
        throw new IOException("The Android virtual device did not finish booting.");
    }

    private String findAvd(String name) throws IOException {
        String adb = tool("adb", "platform-tools").toString();
        for (String line : output(List.of(adb, "devices")).lines().toList()) {
            String[] parts = line.trim().split("\\s+");
            if (parts.length < 2 || !parts[0].startsWith("emulator-") || !parts[1].equals("device")) continue;
            try {
                if (output(List.of(adb, "-s", parts[0], "emu", "avd", "name")).lines().anyMatch(name::equals))
                    return parts[0];
            } catch (IOException ignored) { /* emulator may still be booting */ }
        }
        return null;
    }

    static String output(List<String> args) throws IOException {
        Process process = new ProcessBuilder(args).redirectErrorStream(true).start();
        var reader = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try { return new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8); }
            catch (IOException ex) { throw new java.io.UncheckedIOException(ex); }
        });
        try {
            if (!process.waitFor(12, TimeUnit.SECONDS)) throw new IOException("Android SDK command timed out.");
            String result = reader.get(2, TimeUnit.SECONDS);
            if (process.exitValue() != 0) throw new IOException("Android SDK command failed: " + result.trim());
            return result;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Android SDK command interrupted.", ex);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ex) {
            throw new IOException("Could not read Android SDK command output.", ex);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    @Override public void close() {
        closed = true;
        for (Process process : owned) {
            process.descendants().forEach(ProcessHandle::destroy);
            process.destroy();
        }
        owned.clear();
    }
}
