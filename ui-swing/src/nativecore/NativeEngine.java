package nativecore;

import javax.swing.SwingUtilities;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** JNI boundary. Frame decode and socket I/O stay on native/background threads. */
final class NativeEngine {
    record DeviceConfig(int port, String token) { }
    record FrameInfo(int width, int height, long sequence, String status) { }
    private static final int MAX_BYTES = 1440 * 2560 * 4;
    private static final boolean LOADED;
    private static final String LOAD_ERROR;
    static {
        boolean loaded = false;
        String error = "";
        try {
            System.loadLibrary("jawt");
            String path = System.getProperty("nativecore.library", "");
            if (path.isBlank()) System.loadLibrary("nativecore_engine");
            else {
                java.nio.file.Path library = java.nio.file.Path.of(path).toAbsolutePath();
                preloadWindowsLibraries(library.getParent());
                System.load(library.toString());
            }
            loaded = true;
        } catch (UnsatisfiedLinkError | SecurityException ex) { error = ex.getMessage(); }
        LOADED = loaded;
        LOAD_ERROR = error;
    }
    private static void preloadWindowsLibraries(java.nio.file.Path folder) {
        if (!System.getProperty("os.name").toLowerCase().contains("win") || folder == null) return;
        for (String name : new String[]{"libwinpthread-1", "libgcc_s_seh-1", "libstdc++-6",
                "avutil-", "swresample-", "avcodec-", "swscale-"}) {
            try (var files = java.nio.file.Files.list(folder)) {
                files.filter(file -> file.getFileName().toString().startsWith(name) && file.toString().endsWith(".dll"))
                    .sorted().forEach(file -> System.load(file.toAbsolutePath().toString()));
            } catch (java.io.IOException ignored) { /* main load reports unavailable dependencies */ }
        }
    }
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "nativecore-frame-worker"); thread.setDaemon(true); return thread;
    });
    private volatile ScheduledFuture<?> pollTask;
    private ByteBuffer pixels;
    private long lastSequence;
    private long presented;
    private final java.util.concurrent.atomic.AtomicReference<PendingFrame> pendingFrame = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean deliveryQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private record PendingFrame(BufferedImage image, String status) { }
    private volatile boolean running;
    private volatile CompletableFuture<Void> firstFrame = new CompletableFuture<>();
    private final java.util.concurrent.atomic.AtomicBoolean repaintRequested = new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean externalFrameQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private BiConsumer<BufferedImage, String> receiver;
    private Consumer<FrameInfo> frameInfoReceiver;
    private final java.util.concurrent.atomic.AtomicReference<FrameInfo> pendingInfo = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean infoQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private Consumer<String> logReceiver = line -> { };
    private Consumer<String> statusReceiver = line -> { };
    private String lastStatus = "";

    NativeEngine() { }

    private void ensurePolling(int intervalMs) {
        if (LOADED && pollTask == null) {
            pollTask = worker.scheduleWithFixedDelay(this::pollFrame, 0, intervalMs, TimeUnit.MILLISECONDS);
        }
    }

    private void stopPolling() {
        ScheduledFuture<?> task = pollTask;
        if (task != null) {
            task.cancel(false);
            pollTask = null;
        }
    }
    boolean available() { return LOADED; }
    String loadError() { return LOAD_ERROR; }
    void onFrame(BiConsumer<BufferedImage, String> receiver) { this.receiver = receiver; }
    void onFrameInfo(Consumer<FrameInfo> receiver) { frameInfoReceiver = receiver; }
    void onLog(Consumer<String> receiver) { logReceiver = receiver; }
    void onStatus(Consumer<String> receiver) { statusReceiver = receiver; }
    void reportStatus(String status) { SwingUtilities.invokeLater(() -> statusReceiver.accept(status)); }

    CompletableFuture<Void> startEngine(DeviceConfig config) {
        if (!LOADED) return CompletableFuture.failedFuture(new IllegalStateException(LOAD_ERROR));
        return CompletableFuture.runAsync(() -> {
            ensurePolling(8);
            firstFrame = new CompletableFuture<>();
            lastStatus = "";
            nStart(config == null ? 0 : config.port(), config == null ? "" : config.token());
            lastSequence = presented = 0;
            running = true;
        }, worker);
    }
    CompletableFuture<Void> firstFrame() { return firstFrame; }

    void cancelPendingFrame() { firstFrame.cancel(false); }

    CompletableFuture<Void> stopEngine() {
        if (!LOADED) return CompletableFuture.completedFuture(null);
        return CompletableFuture.runAsync(() -> { running = false; stopPolling(); nStop(); lastSequence = 0; }, worker);
    }
    CompletableFuture<Void> startExternalFrames() {
        if (!LOADED) return CompletableFuture.failedFuture(new IllegalStateException(LOAD_ERROR));
        return CompletableFuture.runAsync(() -> {
            // Incoming RGBA frames request presentation directly. Keep a slower poll for repaint and status.
            ensurePolling(32);
            firstFrame = new CompletableFuture<>();
            lastStatus = "";
            nStartExternal();
            lastSequence = presented = 0;
            running = true;
        }, worker);
    }
    boolean submitRgba(ByteBuffer frame, int width, int height) {
        if (!LOADED || !running || !nSubmitFrame(frame, width, height)) return false;
        if (externalFrameQueued.compareAndSet(false, true)) {
            try {
                worker.execute(() -> {
                    externalFrameQueued.set(false);
                    pollFrame();
                });
            } catch (java.util.concurrent.RejectedExecutionException closed) {
                externalFrameQueued.set(false);
                return false;
            }
        }
        return true;
    }
    void sendTouchEvent(int action, int x, int y) { if (LOADED && running) worker.execute(() -> nTouch(action, x, y)); }
    void sendKeyEvent(int keyCode, int action) { if (LOADED && running) worker.execute(() -> nKey(keyCode, action)); }
    void sendText(String text) {
        if (LOADED && running) worker.execute(() -> nText(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    void rotateDevice() { if (LOADED && running) worker.execute(NativeEngine::nRotate); }
    void triggerDevMenu() { if (LOADED && running) worker.execute(NativeEngine::nDevMenu); }
    long attachCanvas(java.awt.Canvas canvas) {
        long handle = LOADED && canvas != null ? nAttachCanvas(canvas) : 0L;
        if (handle != 0) requestBlit();
        return handle;
    }
    void detachCanvas() { if (LOADED) nDetachCanvas(); }
    void requestBlit() { repaintRequested.set(true); }
    void updateSkinMask(String path, int radius, int displayWidth) {
        if (LOADED && !worker.isShutdown()) worker.execute(() -> {
            nSetSkinMask(path == null ? "" : path, radius, displayWidth);
            requestBlit();
        });
    }
    CompletableFuture<Void> close() { detachCanvas(); return stopEngine().whenComplete((ok, error) -> worker.shutdown()); }
    CompletableFuture<BufferedImage> captureFrame() {
        return CompletableFuture.supplyAsync(this::copyImage, worker);
    }

    private void pollFrame() {
        for (String line : nDrainLogs()) SwingUtilities.invokeLater(() -> logReceiver.accept(line));
        if (!running) return;
        // A frame is published together with its status. Never attach an earlier idle status to a new frame.
        long metadata = nFrameInfo();
        String status = nStatus();
        if (!status.equals(lastStatus)) {
            lastStatus = status;
            String lower = status.toLowerCase(java.util.Locale.ROOT);
            if (lower.contains("failed") || lower.contains("disconnected")
                    || lower.contains("unavailable") || lower.contains("requires") || lower.startsWith("invalid")) {
                firstFrame.completeExceptionally(new IllegalStateException(status));
            }
            SwingUtilities.invokeLater(() -> statusReceiver.accept(status));
        }
        boolean redraw = repaintRequested.getAndSet(false);
        long sequence = metadata >>> 32;
        int width = (int) ((metadata >>> 16) & 0xffff), height = (int) (metadata & 0xffff);
        if (metadata == 0 || width < 1 || height < 1 ||
            width > 2560 || height > 2560 || (long) width * height * 4 > MAX_BYTES) return;
        boolean newFrame = sequence != lastSequence;
        if (newFrame || redraw) {
            boolean drawn = nBlitHwnd();
            if (newFrame && drawn) presented++;
        }
        if (!newFrame) return;
        lastSequence = sequence;
        firstFrame.complete(null);
        if (frameInfoReceiver != null) {
            pendingInfo.set(new FrameInfo(width, height, presented, status));
            if (infoQueued.compareAndSet(false, true)) SwingUtilities.invokeLater(() -> {
                infoQueued.set(false);
                FrameInfo latest = pendingInfo.getAndSet(null);
                if (latest != null && running) frameInfoReceiver.accept(latest);
            });
        }
        if (receiver == null) return;
        BufferedImage image = copyImage();
        if (image == null) return;
        pendingFrame.set(new PendingFrame(image, status));
        if (deliveryQueued.compareAndSet(false, true)) SwingUtilities.invokeLater(this::deliverLatest);
    }

    private BufferedImage copyImage() {
        if (pixels == null) pixels = ByteBuffer.allocateDirect(MAX_BYTES);
        long metadata = nCopyFrame(pixels);
        int width = (int) ((metadata >>> 16) & 0xffff), height = (int) (metadata & 0xffff);
        if (metadata == 0 || width < 1 || height < 1 || (long) width * height * 4 > MAX_BYTES) return null;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int[] destination = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        byte[] source = new byte[width * height * 4];
        pixels.position(0); pixels.get(source);
        for (int i = 0, p = 0; i < destination.length; i++, p += 4) {
            destination[i] = 0xff000000 | ((source[p] & 0xff) << 16) | ((source[p + 1] & 0xff) << 8) | (source[p + 2] & 0xff);
        }
        return image;
    }

    private void deliverLatest() {
        deliveryQueued.set(false);
        PendingFrame frame = pendingFrame.getAndSet(null);
        if (frame != null && receiver != null && running) receiver.accept(frame.image(), frame.status());
    }

    private static native void nStart(int port, String token);
    private static native void nStop();
    private static native void nStartExternal();
    static native ByteBuffer nMapEmulatorFrames(String name, int capacity, long[] handle);
    static native void nUnmapEmulatorFrames(ByteBuffer buffer, long handle);
    private static native boolean nSubmitFrame(ByteBuffer pixels, int width, int height);
    private static native long nCopyFrame(ByteBuffer target);
    private static native long nFrameInfo();
    private static native String nStatus();
    private static native String[] nDrainLogs();
    private static native void nTouch(int action, int x, int y);
    private static native void nKey(int keyCode, int action);
    private static native void nText(byte[] utf8);
    private static native void nRotate();
    private static native void nDevMenu();
    private static native long nAttachCanvas(java.awt.Canvas canvas);
    private static native void nDetachCanvas();
    private static native boolean nBlitHwnd();
    private static native String nSdkStatusJson();
    private static native String nListDevicesJson();
    static native String nListProfilesJson();
    private static native String nListAvdsJson();
    private static native String nListSystemImagesJson();
    private static native String nLaunchAvdJson(String name, boolean coldBoot, boolean docked);
    private static native String nStopEmulatorJson(String serial);
    private static native String nConnectAdbJson(String target);
    private static native String nWipeAvdJson(String name);
    private static native String nCreateAvdJson(String name, String sysImagePkg, String deviceProfile);
    private static native String nDeleteAvdJson(String name);
    private static native String nEmulatorEndpointJson(String serial);
    private static native String nSkinLayoutJson(String skinPath);
    private static native void nSetSkinMask(String maskPath, int cornerRadius, int displayWidth);
    private static native byte[] nDecodeImageRgba(String filePath, int[] outDims);
    private static native void nShutdownEmulators();

    public record AvdLaunchResult(boolean ok, String serial, int grpcPort, String error) {}

    public record OpResult(boolean ok, String error) {}

    public static BackendBridge.SdkStatus sdkStatus() {
        var m = Json.object(Json.parse(nSdkStatusJson()));
        return new BackendBridge.SdkStatus(
            Json.string(m.get("sdkRoot")),
            Json.string(m.get("adb")),
            Json.string(m.get("emulator")),
            Json.string(m.get("avdmanager")),
            Json.string(m.get("avdHome")),
            Json.bool(m.get("ready"))
        );
    }

    public static java.util.List<BackendBridge.DeviceInfo> listDevices() {
        java.util.List<BackendBridge.DeviceInfo> list = new java.util.ArrayList<>();
        for (Object item : Json.array(Json.parse(nListDevicesJson()))) {
            var m = Json.object(item);
            list.add(new BackendBridge.DeviceInfo(
                Json.string(m.get("id")),
                Json.string(m.get("name")),
                Json.string(m.get("kind")),
                Json.string(m.get("state")),
                Json.string(m.get("avdName")),
                intVal(m.get("grpcPort"), 0),
                Json.bool(m.get("managed"))
            ));
        }
        return list;
    }

    public static java.util.List<BackendBridge.AvdInfo> listAvds() {
        java.util.List<BackendBridge.AvdInfo> list = new java.util.ArrayList<>();
        for (Object item : Json.array(Json.parse(nListAvdsJson()))) {
            var m = Json.object(item);
            list.add(new BackendBridge.AvdInfo(
                Json.string(m.get("name")),
                Json.string(m.get("displayName")),
                Json.string(m.get("abi")),
                Json.string(m.get("target")),
                intVal(m.get("apiLevel"), 0),
                Json.string(m.get("apiText")),
                Json.string(m.get("androidVersion")),
                Json.string(m.get("device")),
                Json.string(m.get("resolution")),
                intVal(m.get("ramMb"), 0),
                Json.bool(m.get("playStore")),
                Json.string(m.get("runningSerial")),
                intVal(m.get("grpcPort"), 0),
                Json.string(m.get("state")),
                Json.string(m.get("skinName")),
                Json.string(m.get("skinPath"))
            ));
        }
        return list;
    }

    public static java.util.List<BackendBridge.SystemImageInfo> listSystemImages() {
        java.util.List<BackendBridge.SystemImageInfo> list = new java.util.ArrayList<>();
        for (Object item : Json.array(Json.parse(nListSystemImagesJson()))) {
            var m = Json.object(item);
            list.add(new BackendBridge.SystemImageInfo(
                Json.string(m.get("pkg")),
                Json.string(m.get("api")),
                Json.string(m.get("tag")),
                Json.string(m.get("abi")),
                Json.string(m.get("display"))
            ));
        }
        return list;
    }

    public static AvdLaunchResult launchAvd(String name, boolean coldBoot, boolean docked) {
        var m = Json.object(Json.parse(nLaunchAvdJson(name == null ? "" : name, coldBoot, docked)));
        return new AvdLaunchResult(
            Json.bool(m.get("ok")),
            Json.string(m.get("serial")),
            intVal(m.get("grpcPort"), 0),
            Json.string(m.get("error"))
        );
    }

    public static OpResult stopEmulator(String serial) {
        return parseOp(nStopEmulatorJson(serial == null ? "" : serial));
    }

    public static OpResult connectAdb(String target) {
        return parseOp(nConnectAdbJson(target == null ? "" : target.trim()));
    }

    public static OpResult wipeAvd(String name) {
        return parseOp(nWipeAvdJson(name == null ? "" : name));
    }

    public static OpResult createAvd(String name, String systemImagePkg, String deviceProfile) {
        return parseOp(nCreateAvdJson(
            name == null ? "" : name,
            systemImagePkg == null ? "" : systemImagePkg,
            deviceProfile == null ? "" : deviceProfile
        ));
    }

    public static OpResult deleteAvd(String name) {
        return parseOp(nDeleteAvdJson(name == null ? "" : name));
    }

    public static java.util.Optional<AndroidEmulators.Endpoint> emulatorEndpoint(String serial) {
        if (serial == null || serial.isBlank()) return java.util.Optional.empty();
        var m = Json.object(Json.parse(nEmulatorEndpointJson(serial)));
        int port = intVal(m.get("port"), 0);
        String token = Json.string(m.get("token"));
        if (port <= 0 || token.isEmpty()) return java.util.Optional.empty();
        return java.util.Optional.of(new AndroidEmulators.Endpoint(port, token));
    }

    public static BackendBridge.DeviceSkin loadSkin(String skinPath) {
        if (skinPath == null || skinPath.isBlank()) return null;
        var m = Json.object(Json.parse(nSkinLayoutJson(skinPath)));
        int outerW = intVal(m.get("outerW"), 0);
        int outerH = intVal(m.get("outerH"), 0);
        int displayX = intVal(m.get("displayX"), 0);
        int displayY = intVal(m.get("displayY"), 0);
        int displayW = intVal(m.get("displayW"), 0);
        int displayH = intVal(m.get("displayH"), 0);
        int cornerRadius = intVal(m.get("cornerRadius"), 32);
        String backPath = Json.string(m.get("backImage"));
        String maskPath = Json.string(m.get("maskImage"));
        if (outerW <= 0 || outerH <= 0 || displayW <= 0 || displayH <= 0 || backPath.isEmpty()) {
            return null;
        }
        var backImg = decodeSkinImage(backPath);
        if (backImg == null) return null;
        var maskImg = maskPath.isEmpty() ? null : decodeSkinImage(maskPath);
        return new BackendBridge.DeviceSkin(
            Json.string(m.get("skinPath")),
            outerW, outerH, displayX, displayY, displayW, displayH, cornerRadius,
            backImg, maskImg, maskPath
        );
    }


    private static java.awt.image.BufferedImage decodeSkinImage(String filePath) {
        int[] dims = new int[2];
        byte[] rgba = nDecodeImageRgba(filePath, dims);
        int w = dims[0], h = dims[1];
        if (rgba == null || w <= 0 || h <= 0 || rgba.length < w * h * 4) return null;
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        int[] argb = new int[w * h];
        for (int i = 0, p = 0; i < argb.length; i++, p += 4) {
            int r = rgba[p] & 0xFF;
            int g = rgba[p + 1] & 0xFF;
            int b = rgba[p + 2] & 0xFF;
            int a = rgba[p + 3] & 0xFF;
            argb[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
        img.setRGB(0, 0, w, h, argb, 0, w);
        return img;
    }

    public static void shutdownEmulators() {
        nShutdownEmulators();
    }

    private static OpResult parseOp(String rawJson) {
        var m = Json.object(Json.parse(rawJson));
        return new OpResult(Json.bool(m.get("ok")), Json.string(m.get("error")));
    }

    private static int intVal(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }
}
