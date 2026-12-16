package nativecore;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/** Owns one authenticated, parent-bound Rust engine process. */
final class EngineClient implements AutoCloseable {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String token;
    private final Process process;
    private final int port;
    private WebSocket logs;
    private volatile boolean closing;

    EngineClient() throws IOException {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        token = HexFormat.of().formatHex(random);
        Path binary = locateEngine();
        ProcessBuilder builder = new ProcessBuilder(binary.toString(), Long.toString(ProcessHandle.current().pid()));
        NodeToolchain.windowsNpmDirectory().ifPresent(bin -> NodeToolchain.addToPath(builder, bin));
        builder.environment().put("NATIVECORE_SESSION_TOKEN", token);
        process = builder.start();
        BufferedReader output = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        var portLine = CompletableFuture.supplyAsync(() -> {
            try { return output.readLine(); }
            catch (IOException ex) { throw new RuntimeException(ex); }
        });
        try {
            String value = portLine.get(15, java.util.concurrent.TimeUnit.SECONDS);
            port = Integer.parseInt(value);
            if (port < 1 || port > 65535) throw new NumberFormatException(value);
        } catch (Exception ex) {
            process.destroyForcibly();
            throw new IOException("NativeCore engine could not start. Check core-server.exe beside the launcher.", ex);
        }
        Thread stderr = new Thread(() -> {
            try (var stream = process.getErrorStream()) { stream.transferTo(System.err); }
            catch (IOException ignored) { }
        }, "nativecore-engine-stderr");
        stderr.setDaemon(true);
        stderr.start();
    }

    private static Path locateEngine() throws IOException {
        String explicit = System.getProperty("nativecore.engine", "");
        if (!explicit.isBlank()) {
            Path path = Path.of(explicit).toAbsolutePath();
            if (Files.isRegularFile(path)) return path;
        }
        String executable = System.getProperty("os.name").toLowerCase().contains("win") ? "core-server.exe" : "core-server";
        Path home = Path.of(System.getProperty("nativecore.home", ".")).toAbsolutePath();
        for (Path path : new Path[]{
            home.resolve(executable),
            home.resolve("core-server/target/release/" + executable).normalize(),
            home.resolve("core-server/target/debug/" + executable).normalize(),
            home.resolve("../core-server/target/release/" + executable).normalize(),
            home.resolve("../core-server/target/debug/" + executable).normalize()
        }) {
            if (Files.isRegularFile(path)) return path;
        }
        throw new IOException("core-server executable was not found beside the Swing launcher or in core-server/target.");
    }

    CompletableFuture<Object> get(String path) { return request("GET", path, null); }
    CompletableFuture<Object> post(String path, Map<String, ?> body) { return request("POST", path, body); }
    String sessionToken() { return token; }

    private CompletableFuture<Object> request(String method, String path, Object body) {
        boolean androidRun = body instanceof Map<?, ?> args &&
            ("run_android".equals(args.get("action")) || "reinstall_debug".equals(args.get("action")));
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
            .header("Authorization", "Bearer " + token)
            .timeout(Duration.ofSeconds(androidRun ? 120 : 30));
        if ("POST".equals(method)) builder.header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(Json.stringify(body), StandardCharsets.UTF_8));
        else builder.GET();
        return http.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            .thenApply(response -> {
                Object json = Json.parse(response.body());
                if (response.statusCode() / 100 != 2) {
                    throw new IllegalStateException(Json.string(Json.object(json).getOrDefault("error", "Engine error " + response.statusCode())));
                }
                return json;
            });
    }

    void listen(Consumer<Map<String, Object>> onMessage, Consumer<String> onFailure) {
        if (closing) return;
        http.newWebSocketBuilder().header("Authorization", "Bearer " + token)
            .buildAsync(URI.create("ws://127.0.0.1:" + port + "/ws/logs"), new WebSocket.Listener() {
                private final StringBuilder pending = new StringBuilder();
                @Override public void onOpen(WebSocket socket) { logs = socket; socket.request(1); }
                @Override public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
                    pending.append(data);
                    if (last) {
                        try { onMessage.accept(Json.object(Json.parse(pending.toString()))); }
                        catch (RuntimeException ex) { onFailure.accept(ex.getMessage()); }
                        pending.setLength(0);
                    }
                    socket.request(1);
                    return null;
                }
                @Override public CompletionStage<?> onClose(WebSocket socket, int status, String reason) {
                    if (!closing) reconnect(onMessage, onFailure);
                    return null;
                }
                @Override public void onError(WebSocket socket, Throwable error) {
                    if (!closing) reconnect(onMessage, onFailure);
                }
            }).exceptionally(error -> { if (!closing) reconnect(onMessage, onFailure); return null; });
    }

    private void reconnect(Consumer<Map<String, Object>> onMessage, Consumer<String> onFailure) {
        CompletableFuture.delayedExecutor(2, java.util.concurrent.TimeUnit.SECONDS)
            .execute(() -> { if (!closing) listen(onMessage, onFailure); });
    }

    static String query(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    @Override public void close() {
        closing = true;
        if (logs != null) logs.abort();
        // The engine also watches this process PID and its stdin pipe.
        try { process.getOutputStream().close(); } catch (IOException ignored) { }
        Thread cleanup = new Thread(() -> {
            try {
                if (!process.waitFor(18, java.util.concurrent.TimeUnit.SECONDS)) {
                    process.destroy();
                    if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                process.destroy();
            }
        }, "nativecore-engine-shutdown");
        cleanup.setDaemon(true);
        cleanup.start();
    }
}
