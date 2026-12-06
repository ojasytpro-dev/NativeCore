package nativecore;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Run manually against the built JNI DLL; validates the direct RGBA frame boundary. */
public final class NativeEngineSmoke {
    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        System.setProperty("nativecore.library", args[0]);
        NativeEngine engine = new NativeEngine();
        if (!engine.available()) throw new IllegalStateException(engine.loadError());
        CountDownLatch frame = new CountDownLatch(1);
        engine.onFrame((image, status) -> {
            if (image.getWidth() != 390 || image.getHeight() != 844 || !status.startsWith("Demo frame"))
                throw new AssertionError("Unexpected native demo frame");
            frame.countDown();
        });
        engine.startEngine(null).get(5, TimeUnit.SECONDS);
        if (!frame.await(5, TimeUnit.SECONDS)) throw new AssertionError("No RGBA frame from JNI");
        engine.close().get(5, TimeUnit.SECONDS);
        System.out.println("Native RGBA JNI smoke test passed");
    }
}
