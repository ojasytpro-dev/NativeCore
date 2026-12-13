package nativecore;

import com.android.emulator.control.DisplayConfigurations;
import com.android.emulator.control.EmulatorControllerGrpc;
import com.android.emulator.control.Image;
import com.android.emulator.control.ImageFormat;
import com.android.emulator.control.ImageTransport;
import com.android.emulator.control.KeyboardEvent;
import com.android.emulator.control.Touch;
import com.android.emulator.control.WheelEvent;
import com.android.emulator.control.InputEvent;
import com.android.emulator.control.MouseEvent;
import com.android.emulator.control.TouchEvent;
import com.google.protobuf.Empty;
import io.grpc.Context;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.StreamObserver;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Authenticated loopback EmulatorController transport using the SDK's public protobuf contract. */
final class EmulatorGrpcClient implements AutoCloseable {
    // Raw RGBA throughput matters more than extra pixels above the dock's typical height.
    private static final int PREVIEW_MAX_EDGE = 960;
    private static final int FRAME_CAPACITY = PREVIEW_MAX_EDGE * PREVIEW_MAX_EDGE * 4;
    private static final long UNWRITTEN_FRAME = 0x173bc17e29ad64f2L;
    private final ManagedChannel channel;
    private final EmulatorControllerGrpc.EmulatorControllerStub stub;
    private final Context.CancellableContext context = Context.current().withCancellation();
    private final NativeEngine video;
    private final Consumer<String> onFailure;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CompletableFuture<Void> firstFrame = new CompletableFuture<>();
    private ByteBuffer rgba;
    private ByteBuffer sharedFrames;
    private final long[] sharedHandle = new long[1];
    private volatile int physicalWidth, physicalHeight;
    private volatile int frameWidth, frameHeight;

    EmulatorGrpcClient(AndroidEmulators.Endpoint endpoint, NativeEngine video, Consumer<String> onFailure) {
        this.video = video;
        this.onFailure = onFailure;
        channel = NettyChannelBuilder.forAddress("127.0.0.1", endpoint.port())
            .usePlaintext().maxInboundMessageSize(16 * 1024 * 1024).build();
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer " + endpoint.token());
        stub = EmulatorControllerGrpc.newStub(channel).withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    CompletableFuture<Void> start() {
        context.run(() -> {
            // Query original display size so scaled video coordinates map to real touch coordinates.
            stub.withDeadlineAfter(8, TimeUnit.SECONDS).getDisplayConfigurations(Empty.getDefaultInstance(),
                new StreamObserver<DisplayConfigurations>() {
                    @Override public void onNext(DisplayConfigurations displays) {
                        displays.getDisplaysList().stream().filter(d -> d.getDisplay() == 0).findFirst().ifPresent(d -> {
                            physicalWidth = d.getWidth();
                            physicalHeight = d.getHeight();
                        });
                    }
                    @Override public void onError(Throwable error) { /* screenshot stream still supplies view dimensions */ }
                    @Override public void onCompleted() { }
                });
            startVideo(true);
        });
        return firstFrame;
    }

    private synchronized void startVideo(boolean trySharedMemory) {
        if (closed.get()) return;
        var format = ImageFormat.newBuilder().setFormat(ImageFormat.ImgFormat.RGBA8888)
            .setWidth(PREVIEW_MAX_EDGE).setHeight(PREVIEW_MAX_EDGE);
        if (trySharedMemory) {
            // EmulatorController uses a named Win32 mapping for non-file handles.
            String name = "nativecore-" + UUID.randomUUID();
            sharedFrames = NativeEngine.nMapEmulatorFrames(name, FRAME_CAPACITY, sharedHandle);
            if (sharedFrames != null) {
                sharedFrames.putLong(0, UNWRITTEN_FRAME);
                format.setTransport(ImageTransport.newBuilder()
                    .setChannel(ImageTransport.TransportChannel.MMAP).setHandle(name));
            }
        }
        boolean requestedSharedMemory = sharedFrames != null;
        // Static displays need no idle deadline. Retry the inline transport if shared memory is unavailable.
        var streamContext = context.withCancellation();
        streamContext.run(() -> stub.streamScreenshot(format.build(), new StreamObserver<Image>() {
            @Override public void onNext(Image image) {
                if (!streamContext.isCancelled()) receiveFrame(image, streamContext);
            }
            @Override public void onError(Throwable error) {
                if (!streamContext.isCancelled()) {
                    streamEnded(requestedSharedMemory, "EmulatorController disconnected (" + Status.fromThrowable(error).getCode() + ").");
                }
                streamContext.cancel(null);
            }
            @Override public void onCompleted() {
                if (!streamContext.isCancelled()) streamEnded(requestedSharedMemory, "EmulatorController video stream closed.");
                streamContext.cancel(null);
            }
        }));
    }

    private synchronized void receiveFrame(Image image, Context.CancellableContext streamContext) {
        if (closed.get()) return;
        int w = image.getFormat().getWidth(), h = image.getFormat().getHeight();
        if (w == 0 && h == 0) return; // The display can become inactive and resume later.
        long count = (long) w * h * 4;
        boolean mapped = image.getFormat().getTransport().getChannel() == ImageTransport.TransportChannel.MMAP;
        if (w < 1 || h < 1 || count > FRAME_CAPACITY ||
                (mapped ? sharedFrames == null : count != image.getImage().size())) {
            fail("EmulatorController returned an invalid RGBA frame.");
            return;
        }
        ByteBuffer pixels = sharedFrames;
        if (mapped && count >= Long.BYTES && !firstFrame.isDone() && pixels.getLong(0) == UNWRITTEN_FRAME) {
            streamContext.cancel(null);
            closeSharedFrames();
            startVideo(false);
            return;
        }
        if (!mapped) {
            if (rgba == null) rgba = ByteBuffer.allocateDirect(FRAME_CAPACITY);
            rgba.clear();
            image.getImage().copyTo(rgba);
            rgba.flip();
            pixels = rgba;
        }
        frameWidth = w;
        frameHeight = h;
        if (video.submitRgba(pixels, w, h)) firstFrame.complete(null);
        else fail("Native renderer rejected the EmulatorController frame.");
    }

    private synchronized void streamEnded(boolean requestedSharedMemory, String reason) {
        if (closed.get()) return;
        if (requestedSharedMemory && !firstFrame.isDone()) {
            closeSharedFrames();
            startVideo(false);
        } else {
            fail(reason);
        }
    }

    private void closeSharedFrames() {
        if (sharedFrames == null) return;
        NativeEngine.nUnmapEmulatorFrames(sharedFrames, sharedHandle[0]);
        sharedFrames = null;
        sharedHandle[0] = 0;
    }

    private void fail(String reason) {
        if (firstFrame.completeExceptionally(new IllegalStateException(reason))) return;
        if (!closed.get()) onFailure.accept(reason);
    }

    private StreamObserver<InputEvent> inputStream;
    private volatile boolean streamUnavailable;
    private volatile boolean wheelSupported;

    void setWheelSupported(boolean supported) { wheelSupported = supported; }

    // Serialize mouse and touch on one connection. Older SDKs only have unary sendTouch.
    private final Object inputLock = new Object();

    private boolean send(InputEvent event) {
        // Never wait for receiveFrame's shared-memory copy on the Swing input path.
        synchronized (inputLock) {
            return sendLocked(event);
        }
    }

    private boolean sendLocked(InputEvent event) {
        if (closed.get() || streamUnavailable) return false;
        if (inputStream == null) {
            inputStream = stub.streamInputEvent(new StreamObserver<>() {
                @Override public void onNext(Empty response) {}
                @Override public void onError(Throwable error) { streamUnavailable = true; }
                @Override public void onCompleted() { streamUnavailable = true; }
            });
        }
        try {
            inputStream.onNext(event);
            return true;
        } catch (IllegalStateException closedStream) {
            streamUnavailable = true;
            return false;
        }
    }

    boolean wheel(double x, double y, double rotation) {
        if (!wheelSupported || streamUnavailable || closed.get()) return false;
        int w = physicalWidth, h = physicalHeight;
        if (w < 1 || h < 1) return false;
        if ((frameWidth > frameHeight) != (w > h)) { int swap = w; w = h; h = swap; }
        int delta = (int) Math.round(-120 * rotation);
        return send(InputEvent.newBuilder().setMouseEvent(MouseEvent.newBuilder()
                .setX((int)(x * w)).setY((int)(y * h))).build())
            && send(InputEvent.newBuilder().setWheelEvent(WheelEvent.newBuilder().setDy(delta)).build());
    }

    void touch(int action, int x, int y) {
        if (frameWidth < 1 || frameHeight < 1 || closed.get()) return;
        int w = physicalWidth, h = physicalHeight;
        if (w < 1 || h < 1) return;
        if ((frameWidth > frameHeight) != (w > h)) { int swap = w; w = h; h = swap; }
        int px = (int) Math.clamp((long) x * w / frameWidth, 0, w - 1);
        int py = (int) Math.clamp((long) y * h / frameHeight, 0, h - 1);
        var request = TouchEvent.newBuilder().addTouches(Touch.newBuilder()
            .setX(px).setY(py).setIdentifier(0).setPressure(action == 1 ? 0 : 1024)).build();
        if (!send(InputEvent.newBuilder().setTouchEvent(request).build())) {
            stub.withDeadlineAfter(3, TimeUnit.SECONDS).sendTouch(request, inputObserver());
        }
    }

    void key(int androidCode, int action) {
        String name = Map.ofEntries(Map.entry(3, "GoHome"), Map.entry(4, "GoBack"), Map.entry(26, "Power"),
            Map.entry(24, "AudioVolumeUp"), Map.entry(25, "AudioVolumeDown"), Map.entry(66, "Enter"),
            Map.entry(67, "Backspace"), Map.entry(19, "ArrowUp"), Map.entry(20, "ArrowDown"),
            Map.entry(21, "ArrowLeft"), Map.entry(22, "ArrowRight"), Map.entry(82, "ContextMenu"),
            Map.entry(61, "Tab"), Map.entry(111, "Escape"), Map.entry(187, "AppSwitch")).get(androidCode);
        if (name != null && !closed.get())
            stub.withDeadlineAfter(3, TimeUnit.SECONDS).sendKey(KeyboardEvent.newBuilder().setKey(name)
                .setEventType(action == 1 ? KeyboardEvent.KeyEventType.keyup : KeyboardEvent.KeyEventType.keydown).build(),
                inputObserver());
    }

    void text(String text) {
        if (!closed.get()) stub.withDeadlineAfter(3, TimeUnit.SECONDS)
            .sendKey(KeyboardEvent.newBuilder().setText(text).build(), inputObserver());
    }

    private StreamObserver<Empty> inputObserver() {
        return new StreamObserver<>() {
            @Override public void onNext(Empty value) { }
            @Override public void onError(Throwable error) {
                if (!closed.get()) System.getLogger(EmulatorGrpcClient.class.getName()).log(
                    System.Logger.Level.DEBUG, "Android input RPC failed: " + Status.fromThrowable(error).getCode());
            }
            @Override public void onCompleted() { }
        };
    }

    @Override public synchronized void close() {
        if (!closed.compareAndSet(false, true)) return;
        firstFrame.completeExceptionally(new IllegalStateException("Device connection cancelled."));
        context.cancel(null);
        channel.shutdownNow();
        closeSharedFrames();
    }
}
