package nativecore;

import com.android.emulator.control.DisplayConfigurations;
import com.android.emulator.control.EmulatorControllerGrpc;
import com.android.emulator.control.Image;
import com.android.emulator.control.ImageFormat;
import com.android.emulator.control.KeyboardEvent;
import com.android.emulator.control.Touch;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Authenticated loopback EmulatorController transport using the SDK's public protobuf contract. */
final class EmulatorGrpcClient implements AutoCloseable {
    private final ManagedChannel channel;
    private final EmulatorControllerGrpc.EmulatorControllerStub stub;
    private final Context.CancellableContext context = Context.current().withCancellation();
    private final NativeEngine video;
    private final Consumer<String> onFailure;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CompletableFuture<Void> firstFrame = new CompletableFuture<>();
    private final ByteBuffer rgba = ByteBuffer.allocateDirect(1280 * 1280 * 4);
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
            // Streaming has no idle deadline. Static screens may legitimately emit nothing.
            stub.streamScreenshot(ImageFormat.newBuilder().setFormat(ImageFormat.ImgFormat.RGBA8888)
                .setWidth(1280).setHeight(1280).build(), new StreamObserver<Image>() {
                    @Override public void onNext(Image image) {
                        if (closed.get()) return;
                        int w = image.getFormat().getWidth(), h = image.getFormat().getHeight();
                        long count = (long) w * h * 4;
                        if (w < 1 || h < 1 || count > rgba.capacity() || count != image.getImage().size()) {
                            fail("EmulatorController returned an invalid RGBA frame.");
                            return;
                        }
                        rgba.clear();
                        image.getImage().copyTo(rgba);
                        rgba.flip();
                        frameWidth = w;
                        frameHeight = h;
                        if (video.submitRgba(rgba, w, h)) firstFrame.complete(null);
                        else fail("Native renderer rejected the EmulatorController frame.");
                    }
                    @Override public void onError(Throwable error) {
                        if (!closed.get()) fail("EmulatorController disconnected (" + Status.fromThrowable(error).getCode() + ").");
                    }
                    @Override public void onCompleted() {
                        if (!closed.get()) fail("EmulatorController video stream closed.");
                    }
                });
        });
        return firstFrame;
    }

    private void fail(String reason) {
        if (firstFrame.completeExceptionally(new IllegalStateException(reason))) return;
        if (!closed.get()) onFailure.accept(reason);
    }

    void touch(int action, int x, int y) {
        if (frameWidth < 1 || frameHeight < 1 || closed.get()) return;
        int w = physicalWidth, h = physicalHeight;
        if (w < 1 || h < 1) { onFailure.accept("Could not determine emulator display size for touch input."); return; }
        if ((frameWidth > frameHeight) != (w > h)) { int swap = w; w = h; h = swap; }
        int px = (int) Math.clamp((long) x * w / frameWidth, 0, w - 1);
        int py = (int) Math.clamp((long) y * h / frameHeight, 0, h - 1);
        var request = TouchEvent.newBuilder().addTouches(Touch.newBuilder()
            .setX(px).setY(py).setIdentifier(0).setPressure(action == 1 ? 0 : 1024)).build();
        stub.withDeadlineAfter(3, TimeUnit.SECONDS).sendTouch(request, inputObserver());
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
                if (!closed.get()) onFailure.accept("Android input failed (" + Status.fromThrowable(error).getCode() + ").");
            }
            @Override public void onCompleted() { }
        };
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        firstFrame.completeExceptionally(new IllegalStateException("Device connection cancelled."));
        context.cancel(null);
        channel.shutdownNow();
    }
}
