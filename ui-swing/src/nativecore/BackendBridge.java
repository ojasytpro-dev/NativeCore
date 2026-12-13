package nativecore;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Public UI boundary for the existing authenticated Rust process and JNI video bridge. */
public final class BackendBridge {
    public record Workspace(Path path, String branch) { }
    public record Device(String id, String name, String kind, String avdName) {
        public Device(String id, String name, String kind) { this(id, name, kind, ""); }
        public String label(List<AvdInfo> avds) {
            return avds.stream().filter(a -> a.matches(this)).findFirst()
                .map(AvdInfo::label).orElse(avdName.isBlank() ? name : avdName);
        }
        @Override public String toString() { return name + (kind.isBlank() ? "" : "  ·  " + kind); }
    }
    public record SdkStatus(String sdkRoot, String adb, String emulator, String avdmanager, String avdHome, boolean ready) { }
    public record DeviceInfo(String id, String name, String kind, String state, String avdName, int grpcPort, boolean managed) { }
    public record AvdInfo(
        String name, String displayName, String abi, String target, int apiLevel,
        String apiText, String androidVersion,
        String device, String resolution, int ramMb, boolean playStore,
        String runningSerial, int grpcPort, String state,
        String skinName, String skinPath
    ) {
        public String label() {
            String display = displayName.isBlank() ? name : displayName;
            return apiText.isBlank() || display.endsWith("API " + apiText) ? display : display + " API " + apiText;
        }
        public boolean matches(Device device) {
            // EmulatorController can advertise a display name while ADB uses the AVD ID.
            if (!runningSerial.isBlank()) return runningSerial.equals(device.id());
            return !device.avdName().isBlank() && name.equals(device.avdName().replace(' ', '_'));
        }
    }
    public record DeviceSkin(
        String skinPath,
        int outerW, int outerH,
        int displayX, int displayY,
        int displayW, int displayH,
        int cornerRadius,
        java.awt.image.BufferedImage backImage,
        java.awt.image.BufferedImage maskImage,
        String maskPath
    ) { }
    public record SystemImageInfo(String pkg, String api, String tag, String abi, String display) { }
    public record DeviceFrame(int width, int height, long sequence, String status) { }
    public record Health(boolean metro, String branch) { }
    public record MetroStatus(boolean running, int port, boolean expo) { }
    public record Log(String channel, String level, String text) { }
    public record RouteNode(String name, String path, String file, List<RouteNode> children, String kind, boolean dynamic) {
        public RouteNode(String name, String path, String file, List<RouteNode> children) {
            this(name, path, file, children, "screen", false);
        }
    }
    public record RnProjectInfo(
        String name,
        boolean expo,
        String expoVersion,
        String reactNativeVersion,
        String router,
        String styling,
        boolean typescript,
        boolean newArch,
        String scheme,
        String androidPackage,
        String routesDir,
        boolean hasAndroidDir,
        List<String> dependencies,
        Map<String, String> dependencyVersions,
        Map<String, String> scripts
    ) { }
    public record EditorDiagnostic(int line, int startOffset, int endOffset, boolean isError, String message,
                                   String quickFixLabel, String fixImportSymbol, String fixImportFrom, String source) { }
    public record JsxNode(String tag, String attrs, int depth, int line) { }
    public record FoldingRange(int startLine, int endLine, String kind) { }
    public record RouteRef(String route, int line, int startOffset, int endOffset) { }
    public record SyntaxToken(int startOffset, int endOffset, String kind) { }
    public record EditorAnalysis(long revision, long elapsedUs, List<EditorDiagnostic> diagnostics,
                                 List<JsxNode> treeNodes, List<FoldingRange> folds, List<RouteRef> routes,
                                 List<SyntaxToken> tokens) { }
    public record EditorCompletionItem(String kind, String label, String detail, String source, String insertText,
                                       String autoImportSymbol, String autoImportFrom, boolean isSnippet) { }
    public record EditorCompletions(long revision, int replaceStart, String prefix, List<EditorCompletionItem> items) { }
    public record EditorQuickInfo(long revision, String display, String docs) { }
    public record EditorDefinition(long revision, String relPath, int line) { }

    private final EngineClient api;
    private final NativeEngine video = new NativeEngine();
    private final java.util.concurrent.ExecutorService deviceWorker = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread worker = new Thread(r, "nativecore-device-connection");
        worker.setDaemon(true);
        return worker;
    });
    private final AndroidEmulators emulators = new AndroidEmulators(line -> video.reportStatus("AVD: " + line));
    private final java.util.concurrent.atomic.AtomicLong deviceGeneration = new java.util.concurrent.atomic.AtomicLong();
    private volatile EmulatorGrpcClient grpc;
    private boolean h264Session;
    private volatile String streamSerial = "";
    private volatile boolean closing;

    public BackendBridge() throws IOException { api = new EngineClient(); }

    public void onLogs(Consumer<Log> onLog, Consumer<String> onError) {
        api.listen(event -> {
            String channel = Json.string(event.get("channel"));
            String content = Json.string(event.get("text"));
            if (channel.equals("terminal")) {
                byte[] bytes = new byte[Json.array(event.get("data")).size()];
                int index = 0;
                for (Object value : Json.array(event.get("data")))
                    bytes[index++] = value instanceof Number number ? number.byteValue() : 0;
                content = new String(bytes, StandardCharsets.UTF_8);
            }
            onLog.accept(new Log(channel, Json.string(event.get("level")), content));
        }, onError);
        video.onLog(line -> onLog.accept(new Log("device", "info", line)));
    }

    public void onFrame(BiConsumer<BufferedImage, String> listener) { video.onFrame(listener); }
    public void onDeviceFrame(Consumer<DeviceFrame> listener) {
        video.onFrameInfo(frame -> listener.accept(new DeviceFrame(frame.width(), frame.height(), frame.sequence(), frame.status())));
    }
    public CompletableFuture<BufferedImage> captureDeviceFrame() { return video.captureFrame(); }
    public void onVideoStatus(Consumer<String> listener) { video.onStatus(listener); }
    public boolean videoAvailable() { return video.available(); }
    public String videoError() { return video.loadError(); }

    public CompletableFuture<Workspace> openWorkspace(Path path) {
        return api.post("/workspace", Map.of("path", path.toString())).thenApply(result -> {
            Map<String, Object> data = Json.object(result);
            return new Workspace(Path.of(Json.string(data.get("path"))), Json.string(data.get("branch")));
        });
    }
    public CompletableFuture<String> readFile(String path) {
        return api.get("/workspace/file?path=" + EngineClient.query(path))
            .thenApply(result -> Json.string(Json.object(result).get("content")));
    }
    public CompletableFuture<Void> saveFile(Path workspace, String path, String content) {
        return api.post("/workspace/file", Map.of("workspace", workspace.toString(), "path", path, "content", content))
            .thenApply(ignored -> null);
    }
    public CompletableFuture<Health> health() {
        return api.get("/health").thenApply(result -> {
            Map<String, Object> data = Json.object(result);
            return new Health(Json.bool(data.get("metro")), Json.string(data.get("branch")));
        });
    }
    public CompletableFuture<List<Device>> devices() {
        return CompletableFuture.supplyAsync(() -> {
            if (!video.available()) return List.of();
            List<Device> devices = new ArrayList<>();
            for (DeviceInfo d : NativeEngine.listDevices()) {
                if ("device".equals(d.state()) || d.state().isEmpty()) {
                    devices.add(new Device(d.id(), d.name(), d.kind(), d.avdName()));
                }
            }
            return devices;
        }, deviceWorker);
    }
    public CompletableFuture<List<DeviceInfo>> detailedDevices() {
        return CompletableFuture.supplyAsync(() -> {
            if (!video.available()) return List.of();
            return NativeEngine.listDevices();
        }, deviceWorker);
    }
    public CompletableFuture<List<String>> avds() {
        return CompletableFuture.supplyAsync(() -> {
            if (!video.available()) return List.of();
            try { return emulators.avds(); }
            catch (IOException ex) { throw new java.io.UncheckedIOException(ex); }
        }, deviceWorker);
    }
    public CompletableFuture<List<AvdInfo>> detailedAvds() {
        return CompletableFuture.supplyAsync(() -> {
            if (!video.available()) return List.of();
            return NativeEngine.listAvds();
        }, deviceWorker);
    }
    public CompletableFuture<List<SystemImageInfo>> systemImages() {
        return CompletableFuture.supplyAsync(() -> {
            if (!video.available()) return List.of();
            return NativeEngine.listSystemImages();
        }, deviceWorker);
    }
    public CompletableFuture<SdkStatus> sdkStatus() {
        return CompletableFuture.supplyAsync(() -> {
            if (!video.available()) return new SdkStatus("", "", "", "", "", false);
            return NativeEngine.sdkStatus();
        }, deviceWorker);
    }
    public CompletableFuture<DeviceSkin> loadSkin(String skinPath) {
        return CompletableFuture.supplyAsync(() -> {
            if (!video.available() || skinPath == null || skinPath.isBlank()) return null;
            return NativeEngine.loadSkin(skinPath);
        }, deviceWorker);
    }
    public void applyHardwareSkinMask(String maskPath, int cornerRadius, int displayWidth) {
        if (video.available()) {
            video.updateSkinMask(maskPath, cornerRadius, displayWidth);
        }
    }
    public CompletableFuture<String> launchAvd(String name) {
        return launchAvd(name, false, true);
    }
    public CompletableFuture<String> launchAvd(String name, boolean coldBoot, boolean docked) {
        return CompletableFuture.supplyAsync(() -> {
            if (!video.available()) throw new IllegalStateException(video.loadError());
            try { return emulators.launch(name, coldBoot, docked); }
            catch (IOException ex) { throw new java.io.UncheckedIOException(ex); }
        }, deviceWorker);
    }
    public CompletableFuture<Void> stopEmulator(String serial) {
        return CompletableFuture.runAsync(() -> {
            if (!video.available()) throw new IllegalStateException(video.loadError());
            NativeEngine.OpResult res = NativeEngine.stopEmulator(serial);
            if (!res.ok()) throw new IllegalStateException(res.error().isEmpty() ? "Failed to stop " + serial : res.error());
        }, deviceWorker);
    }
    public CompletableFuture<Void> connectAdb(String target) {
        return CompletableFuture.runAsync(() -> {
            if (!video.available()) throw new IllegalStateException(video.loadError());
            NativeEngine.OpResult res = NativeEngine.connectAdb(target);
            if (!res.ok()) throw new IllegalStateException(res.error().isEmpty() ? "adb connect failed for " + target : res.error());
        }, deviceWorker);
    }
    public CompletableFuture<Void> wipeAvd(String name) {
        return CompletableFuture.runAsync(() -> {
            if (!video.available()) throw new IllegalStateException(video.loadError());
            NativeEngine.OpResult res = NativeEngine.wipeAvd(name);
            if (!res.ok()) throw new IllegalStateException(res.error().isEmpty() ? "Failed to wipe " + name : res.error());
        }, deviceWorker);
    }
    public CompletableFuture<Void> createAvd(String name, String systemImagePkg, String deviceProfile) {
        return CompletableFuture.runAsync(() -> {
            if (!video.available()) throw new IllegalStateException(video.loadError());
            NativeEngine.OpResult res = NativeEngine.createAvd(name, systemImagePkg, deviceProfile);
            if (!res.ok()) throw new IllegalStateException(res.error().isEmpty() ? "Failed to create AVD " + name : res.error());
        }, deviceWorker);
    }
    public CompletableFuture<Void> deleteAvd(String name) {
        return CompletableFuture.runAsync(() -> {
            if (!video.available()) throw new IllegalStateException(video.loadError());
            NativeEngine.OpResult res = NativeEngine.deleteAvd(name);
            if (!res.ok()) throw new IllegalStateException(res.error().isEmpty() ? "Failed to delete AVD " + name : res.error());
        }, deviceWorker);
    }
    public Map<String, String> scripts(Path workspace) {
        try {
            Object json = Json.parse(Files.readString(workspace.resolve("package.json"), StandardCharsets.UTF_8));
            Map<String, String> scripts = new LinkedHashMap<>();
            Json.object(Json.object(json).get("scripts")).forEach((name, command) -> scripts.put(name, Json.string(command)));
            return scripts;
        } catch (Exception ignored) { return Map.of(); }
    }
    public CompletableFuture<Void> startMetro() { return api.post("/metro/start", Map.of()).thenApply(ignored -> null); }
    public CompletableFuture<Void> startExpoWeb() {
        return api.post("/metro/start", Map.of("web", true)).thenApply(ignored -> null);
    }
    public CompletableFuture<Void> stopMetro() { return api.post("/metro/stop", Map.of()).thenApply(ignored -> null); }
    public CompletableFuture<MetroStatus> metroStatus() {
        return api.get("/metro/status").thenApply(reply -> {
            var status = Json.object(reply);
            return new MetroStatus(Json.bool(status.get("running")), ((Number) status.get("port")).intValue(),
                Json.bool(status.get("expo")));
        });
    }
    public CompletableFuture<Void> action(String name, String serial) {
        return action(name, serial, "");
    }
    public CompletableFuture<Void> action(String name, String serial, String value) {
        return api.post("/rn/action", Map.of("action", name, "serial", serial, "value", value)).thenApply(ignored -> null);
    }
    public CompletableFuture<Void> startTerminal(int columns, int rows) {
        return api.post("/terminal/start", Map.of("cols", columns, "rows", rows)).thenApply(ignored -> null);
    }
    public CompletableFuture<Void> terminalInput(String text) {
        return api.post("/terminal/input", Map.of("data", text)).thenApply(ignored -> null);
    }
    public CompletableFuture<Void> resizeTerminal(int columns, int rows) {
        return api.post("/terminal/resize", Map.of("cols", columns, "rows", rows)).thenApply(ignored -> null);
    }
    public CompletableFuture<List<RouteNode>> routes() {
        return api.get("/rn/routes").thenApply(result -> {
            List<RouteNode> nodes = new ArrayList<>();
            for (Object item : Json.array(result)) nodes.add(parseRoute(Json.object(item)));
            return nodes;
        });
    }
    public CompletableFuture<RnProjectInfo> projectInfo() {
        return api.get("/rn/project").thenApply(result -> {
            Map<String, Object> m = Json.object(result);
            List<String> deps = new ArrayList<>();
            for (Object item : Json.array(m.get("dependencies"))) {
                String d = Json.string(item);
                if (!d.isEmpty()) deps.add(d);
            }
            Map<String, String> depVersions = new LinkedHashMap<>();
            Json.object(m.get("dependencyVersions")).forEach((k, v) -> depVersions.put(k, Json.string(v)));
            Map<String, String> scripts = new LinkedHashMap<>();
            Json.object(m.get("scripts")).forEach((k, v) -> scripts.put(k, Json.string(v)));
            return new RnProjectInfo(
                Json.string(m.get("name")),
                Json.bool(m.get("expo")),
                Json.string(m.get("expoVersion")),
                Json.string(m.get("reactNativeVersion")),
                Json.string(m.get("router")),
                Json.string(m.get("styling")),
                Json.bool(m.get("typescript")),
                Json.bool(m.get("newArch")),
                Json.string(m.get("scheme")),
                Json.string(m.get("androidPackage")),
                Json.string(m.get("routesDir")),
                Json.bool(m.get("hasAndroidDir")),
                deps,
                depVersions,
                scripts
            );
        });
    }
    private static RouteNode parseRoute(Map<String, Object> data) {
        List<RouteNode> children = new ArrayList<>();
        for (Object item : Json.array(data.get("children"))) children.add(parseRoute(Json.object(item)));
        String kind = Json.string(data.get("kind"));
        if (kind.isEmpty()) kind = "screen";
        return new RouteNode(
            Json.string(data.get("name")),
            Json.string(data.get("path")),
            Json.string(data.get("file")),
            children,
            kind,
            Json.bool(data.get("dynamic"))
        );
    }
    public CompletableFuture<Void> startStream(String serial) {
        if (!video.available()) return CompletableFuture.failedFuture(new IllegalStateException(video.loadError()));
        long generation = deviceGeneration.incrementAndGet();
        video.cancelPendingFrame();
        EmulatorGrpcClient previous = grpc;
        if (previous != null) previous.close();
        return CompletableFuture.runAsync(() -> {
            if (closing || generation != deviceGeneration.get()) throw new java.util.concurrent.CancellationException();
            try {
                stopVideo();
                streamSerial = serial;
                var endpoint = AndroidEmulators.endpoint(serial);
                if (endpoint.isPresent()) {
                    // The emulator host can supply display frames without running Android's software encoder.
                    try {
                        video.startExternalFrames().get(5, java.util.concurrent.TimeUnit.SECONDS);
                        var client = new EmulatorGrpcClient(endpoint.get(), video, message -> {
                            if (generation == deviceGeneration.get()) video.reportStatus("Error: " + message);
                        });
                        grpc = client;
                        api.post("/rn/action", Map.of("action", "wheel_support", "serial", serial))
                            .thenAccept(reply -> client.setWheelSupported(Json.bool(Json.object(reply).get("wheel"))));
                        if (closing || generation != deviceGeneration.get()) throw new java.util.concurrent.CancellationException();
                        client.start().get(12, java.util.concurrent.TimeUnit.SECONDS);
                        return;
                    } catch (Exception failure) {
                        stopVideo();
                        if (closing || generation != deviceGeneration.get()) throw new java.util.concurrent.CancellationException();
                        streamSerial = serial;
                        video.reportStatus("EmulatorController unavailable. Connecting through Android H.264.");
                    }
                }

                h264Session = true;
                Object result = api.post("/stream/start", Map.of("serial", serial)).join();
                int port = ((Number) Json.object(result).get("port")).intValue();
                video.startEngine(new NativeEngine.DeviceConfig(port, api.sessionToken())).join();
                if (closing || generation != deviceGeneration.get()) throw new java.util.concurrent.CancellationException();
                video.firstFrame().get(15, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception error) {
                try {
                    stopVideo();
                } catch (Exception cleanupFailure) {
                    error.addSuppressed(cleanupFailure);
                }
                throw new java.util.concurrent.CompletionException(error);
            }
        }, deviceWorker);
    }
    public CompletableFuture<Void> startDemo() {
        if (!video.available()) return CompletableFuture.failedFuture(new IllegalStateException(video.loadError()));
        return stopStream().thenCompose(ignored -> video.startEngine(null));
    }
    public CompletableFuture<Void> stopStream() {
        deviceGeneration.incrementAndGet();
        video.cancelPendingFrame();
        EmulatorGrpcClient previous = grpc;
        if (previous != null) previous.close();
        return CompletableFuture.runAsync(this::stopVideo, deviceWorker);
    }
    private void stopVideo() {
        EmulatorGrpcClient previous = grpc;
        grpc = null;
        if (previous != null) previous.close();
        video.stopEngine().join();
        streamSerial = "";
        if (!h264Session) return;
        try {
            api.post("/stream/stop", Map.of()).join();
        } catch (java.util.concurrent.CompletionException failure) {
            // Stop is idempotent. Retry once if an idle HTTP connection was reset.
            if (!(failure.getCause() instanceof java.io.IOException)) throw failure;
            api.post("/stream/stop", Map.of()).join();
        }
        h264Session = false;
    }
    public boolean wheel(double x, double y, double rotation) {
        EmulatorGrpcClient client = grpc;
        return client != null && client.wheel(x, y, rotation);
    }
    public void touch(int action, int x, int y) {
        EmulatorGrpcClient client = grpc;
        if (client != null) client.touch(action, x, y); else video.sendTouchEvent(action, x, y);
    }
    public void key(int keyCode, int action) {
        EmulatorGrpcClient client = grpc;
        if (client != null) client.key(keyCode, action); else video.sendKeyEvent(keyCode, action);
    }
    public void text(String text) {
        EmulatorGrpcClient client = grpc;
        if (client != null) client.text(text); else video.sendText(text);
    }
    public void rotate() {
        if (grpc != null) action("rotate", streamSerial).exceptionally(error -> {
            video.reportStatus("Android rotation failed."); return null;
        });
        else video.rotateDevice();
    }
    public void devMenu() {
        if (grpc != null) action("dev_menu", streamSerial).exceptionally(error -> {
            video.reportStatus("Android Dev Menu failed."); return null;
        });
        else video.triggerDevMenu();
    }
    public CompletableFuture<Void> preparePreview(String serial, boolean metroReady) {
        if (!metroReady) return action("metro_reverse", serial);
        return api.post("/rn/action", Map.of("action", "preview_ready", "serial", serial))
            .thenCompose(reply -> Json.bool(Json.object(reply).get("reload"))
                ? reloadJs() : CompletableFuture.completedFuture(null));
    }

    public CompletableFuture<Void> reloadJs() {
        return metroStatus().thenCompose(status -> {
            if (!status.running()) return CompletableFuture.failedFuture(
                new IllegalStateException("Start Metro for this workspace before reloading JavaScript."));
            var client = java.net.http.HttpClient.newHttpClient();
            if (status.expo()) {
                var listener = new java.net.http.WebSocket.Listener() { };
                return client.newWebSocketBuilder().connectTimeout(java.time.Duration.ofSeconds(5))
                    .buildAsync(java.net.URI.create("ws://127.0.0.1:" + status.port() + "/message"), listener)
                    .thenCompose(socket -> socket.sendText("{\"version\":2,\"method\":\"reload\"}", true)
                        .thenCompose(ignored -> socket.sendClose(java.net.http.WebSocket.NORMAL_CLOSURE, ""))
                        .handle((closed, failure) -> {
                            if (failure != null) {
                                socket.abort();
                                throw new java.util.concurrent.CompletionException(failure);
                            }
                            return null;
                        }));
            }
            var request = java.net.http.HttpRequest.newBuilder(
                java.net.URI.create("http://127.0.0.1:" + status.port() + "/reload"))
                .timeout(java.time.Duration.ofSeconds(5)).GET().build();
            return client.sendAsync(request, java.net.http.HttpResponse.BodyHandlers.discarding())
                .thenApply(reply -> {
                    if (reply.statusCode() / 100 != 2) throw new IllegalStateException("Metro rejected Reload JS.");
                    return null;
                });
        });
    }
    public long attachCanvas(java.awt.Canvas canvas) { return video.attachCanvas(canvas); }
    public void detachCanvas() { video.detachCanvas(); }
    public void requestCanvasRepaint() { video.requestBlit(); }
    public CompletableFuture<EditorAnalysis> editorOpen(String path, String content, long revision) {
        return api.post("/editor/open", Map.of("path", path, "content", content, "revision", revision))
            .thenApply(BackendBridge::parseEditorAnalysis);
    }

    public CompletableFuture<EditorAnalysis> editorDelta(String path, long revision, int offset, int deletedLen, String insertedText) {
        return api.post("/editor/delta", Map.of(
            "path", path,
            "revision", revision,
            "offset", offset,
            "deletedLen", deletedLen,
            "insertedText", insertedText == null ? "" : insertedText
        )).thenApply(BackendBridge::parseEditorAnalysis);
    }

    public CompletableFuture<EditorCompletions> editorCompletions(String path, long revision, int offset) {
        return api.post("/editor/completions", Map.of("path", path, "revision", revision, "offset", offset))
            .thenApply(result -> {
                Map<String, Object> m = Json.object(result);
                List<EditorCompletionItem> items = new ArrayList<>();
                for (Object obj : Json.array(m.get("items"))) {
                    Map<String, Object> it = Json.object(obj);
                    items.add(new EditorCompletionItem(
                        Json.string(it.get("kind")),
                        Json.string(it.get("label")),
                        Json.string(it.get("detail")),
                        Json.string(it.get("source")),
                        Json.string(it.get("insertText")),
                        optString(it.get("autoImportSymbol")),
                        optString(it.get("autoImportFrom")),
                        Json.bool(it.get("isSnippet"))
                    ));
                }
                return new EditorCompletions(num(m.get("revision"), 0), (int) num(m.get("replaceStart"), offset), Json.string(m.get("prefix")), items);
            });
    }

    public CompletableFuture<EditorQuickInfo> editorQuickInfo(String path, long revision, int offset) {
        return api.post("/editor/quickinfo", Map.of("path", path, "revision", revision, "offset", offset))
            .thenApply(result -> {
                Map<String, Object> m = Json.object(result);
                return new EditorQuickInfo(num(m.get("revision"), 0), Json.string(m.get("display")), Json.string(m.get("docs")));
            });
    }

    public CompletableFuture<EditorDefinition> editorDefinition(String path, long revision, int offset) {
        return api.post("/editor/definition", Map.of("path", path, "revision", revision, "offset", offset))
            .thenApply(result -> {
                Map<String, Object> m = Json.object(result);
                return new EditorDefinition(num(m.get("revision"), 0), optString(m.get("relPath")), (int) num(m.get("line"), 0));
            });
    }

    public CompletableFuture<Void> editorClose(String path) {
        return api.post("/editor/close", Map.of("path", path)).thenApply(ignored -> null);
    }

    private static EditorAnalysis parseEditorAnalysis(Object result) {
        Map<String, Object> m = Json.object(result);
        List<EditorDiagnostic> diags = new ArrayList<>();
        for (Object obj : Json.array(m.get("diagnostics"))) {
            Map<String, Object> d = Json.object(obj);
            diags.add(new EditorDiagnostic(
                (int) num(d.get("line"), 1),
                (int) num(d.get("startOffset"), -1),
                (int) num(d.get("endOffset"), -1),
                Json.bool(d.get("isError")),
                Json.string(d.get("message")),
                optString(d.get("quickFixLabel")),
                optString(d.get("fixImportSymbol")),
                optString(d.get("fixImportFrom")),
                Json.string(d.get("source"))
            ));
        }
        List<JsxNode> nodes = new ArrayList<>();
        for (Object obj : Json.array(m.get("treeNodes"))) {
            Map<String, Object> n = Json.object(obj);
            nodes.add(new JsxNode(Json.string(n.get("tag")), Json.string(n.get("attrs")), (int) num(n.get("depth"), 0), (int) num(n.get("line"), 1)));
        }
        List<FoldingRange> folds = new ArrayList<>();
        for (Object obj : Json.array(m.get("folds"))) {
            Map<String, Object> f = Json.object(obj);
            folds.add(new FoldingRange((int) num(f.get("startLine"), 1), (int) num(f.get("endLine"), 1), Json.string(f.get("kind"))));
        }
        List<RouteRef> routes = new ArrayList<>();
        for (Object obj : Json.array(m.get("routes"))) {
            Map<String, Object> r = Json.object(obj);
            routes.add(new RouteRef(Json.string(r.get("route")), (int) num(r.get("line"), 1), (int) num(r.get("startOffset"), 0), (int) num(r.get("endOffset"), 0)));
        }
        List<SyntaxToken> tokens = new ArrayList<>();
        for (Object obj : Json.array(m.get("tokens"))) {
            Map<String, Object> t = Json.object(obj);
            tokens.add(new SyntaxToken((int) num(t.get("startOffset"), 0), (int) num(t.get("endOffset"), 0), Json.string(t.get("kind"))));
        }
        return new EditorAnalysis(num(m.get("revision"), 0), num(m.get("elapsedUs"), 0), diags, nodes, folds, routes, tokens);
    }

    private static long num(Object v, long fallback) {
        return v instanceof Number n ? n.longValue() : fallback;
    }

    private static String optString(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v);
        return s.isEmpty() || "null".equals(s) ? null : s;
    }

    public CompletableFuture<Void> closeAsync() {
        closing = true;
        emulators.close();
        return stopStream().handle((ok, error) -> null).thenCompose(ignored -> video.close())
            .whenComplete((ok, error) -> { deviceWorker.shutdown(); api.close(); });
    }
}
