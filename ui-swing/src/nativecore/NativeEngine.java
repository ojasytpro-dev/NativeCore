package nativecore;

import javax.swing.SwingUtilities;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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
    private final ByteBuffer pixels = ByteBuffer.allocateDirect(MAX_BYTES);
    private long lastSequence;
    private final java.util.concurrent.atomic.AtomicReference<PendingFrame> pendingFrame = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean deliveryQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private record PendingFrame(BufferedImage image, String status) { }
    private volatile boolean running;
    private BiConsumer<BufferedImage, String> receiver;
    private Consumer<FrameInfo> frameInfoReceiver;
    private final java.util.concurrent.atomic.AtomicReference<FrameInfo> pendingInfo = new java.util.concurrent.atomic.AtomicReference<>();
    private final java.util.concurrent.atomic.AtomicBoolean infoQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private Consumer<String> logReceiver = line -> { };
    private Consumer<String> statusReceiver = line -> { };
    private String lastStatus = "";

    NativeEngine() {
        if (LOADED) worker.scheduleAtFixedRate(this::pollFrame, 0, 16, TimeUnit.MILLISECONDS);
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
            nStart(config == null ? 0 : config.port(), config == null ? "" : config.token());
            lastSequence = 0;
            running = true;
        }, worker);
    }
    CompletableFuture<Void> stopEngine() {
        if (!LOADED) return CompletableFuture.completedFuture(null);
        return CompletableFuture.runAsync(() -> { running = false; nStop(); lastSequence = 0; }, worker);
    }
    CompletableFuture<Void> startExternalFrames() {
        if (!LOADED) return CompletableFuture.failedFuture(new IllegalStateException(LOAD_ERROR));
        return CompletableFuture.runAsync(() -> {
            nStartExternal();
            lastSequence = 0;
            running = true;
        }, worker);
    }
    boolean submitRgba(ByteBuffer frame, int width, int height) {
        return LOADED && running && nSubmitFrame(frame, width, height);
    }
    void sendTouchEvent(int action, int x, int y) { if (LOADED && running) worker.execute(() -> nTouch(action, x, y)); }
    void sendKeyEvent(int keyCode, int action) { if (LOADED && running) worker.execute(() -> nKey(keyCode, action)); }
    void sendText(String text) {
        if (LOADED && running) worker.execute(() -> nText(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    void rotateDevice() { if (LOADED && running) worker.execute(NativeEngine::nRotate); }
    void triggerDevMenu() { if (LOADED && running) worker.execute(NativeEngine::nDevMenu); }
    long attachCanvas(java.awt.Canvas canvas) {
        return LOADED && canvas != null ? nAttachCanvas(canvas) : 0L;
    }
    void detachCanvas() { if (LOADED) nDetachCanvas(); }
    void requestBlit() { if (LOADED && running) worker.execute(NativeEngine::nBlitHwnd); }
    CompletableFuture<Void> close() { detachCanvas(); return stopEngine().whenComplete((ok, error) -> worker.shutdown()); }
    CompletableFuture<BufferedImage> captureFrame() {
        return CompletableFuture.supplyAsync(this::copyImage, worker);
    }

    private void pollFrame() {
        for (String line : nDrainLogs()) SwingUtilities.invokeLater(() -> logReceiver.accept(line));
        if (!running) return;
        String status = nStatus();
        if (!status.equals(lastStatus)) {
            lastStatus = status;
            SwingUtilities.invokeLater(() -> statusReceiver.accept(status));
        }
        if (receiver == null && frameInfoReceiver == null) return;
        long metadata = nFrameInfo();
        long sequence = metadata >>> 32;
        int width = (int) ((metadata >>> 16) & 0xffff), height = (int) (metadata & 0xffff);
        if (metadata == 0 || sequence == lastSequence || width < 1 || height < 1 ||
            width > 2560 || height > 2560 || (long) width * height * 4 > MAX_BYTES) return;
        lastSequence = sequence;
        if (frameInfoReceiver != null) {
            pendingInfo.set(new FrameInfo(width, height, sequence, status));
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
    private static native void nBlitHwnd();
}
