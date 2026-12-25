package nativecore;

import com.nativecore.ui.DeviceStageIsland;
import com.nativecore.ui.NativeCoreTheme;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.event.MouseWheelEvent;
import java.io.File;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.*;

/** Run against a disposable, unlocked AVD with Android Settings open. */
public class DeviceDockSmoke {
    static final AtomicReference<NativeEngine.FrameInfo> latest = new AtomicReference<>();
    static JFrame window;
    static DeviceStageIsland panel;

    public static void main(String[] args) throws Exception {
        NativeEngine video = new NativeEngine();
        var endpoint = AndroidEmulators.endpoint(args[0]).orElseThrow();
        try (var client = new EmulatorGrpcClient(endpoint, video, System.err::println)) {
            SwingUtilities.invokeAndWait(() -> {
                NativeCoreTheme.install();
                Runnable noop = () -> {};
                panel = new DeviceStageIsland(noop, noop, noop, noop, noop, noop, noop, noop,
                        k -> {}, client::touch, System.out::println);
                panel.setEmbeddedChrome(true);
                panel.setDevices(List.of(new BackendBridge.Device(args[0], "Pixel 10 API 36.1", "emulator")));
                video.onLog(System.out::println);
                client.setWheelSupported(Boolean.getBoolean("nativecore.test.wheel"));
                panel.setOnWheel(client::wheel);
                panel.setAttachSurfaceHook(video::attachCanvas);
                panel.setDetachSurfaceHook(video::detachCanvas);
                panel.setSurfaceRepaintHook(video::requestBlit);
                window = new JFrame("Device Preview");
                window.add(panel);
                window.setSize(590, 870);
                window.setVisible(true);
                panel.setWorkbenchActive(true);
            });
            video.onFrameInfo(f -> {
                latest.set(f);
                panel.setFrameInfo(new BackendBridge.DeviceFrame(f.width(), f.height(), f.sequence(), f.status()));
            });
            video.startExternalFrames().get(5, TimeUnit.SECONDS);
            client.start().get(15, TimeUnit.SECONDS);
            Thread.sleep(1600);
            SwingUtilities.invokeAndWait(DeviceDockSmoke::checkToolbar);
            var f = latest.get();
            System.out.println(f);
            if (args.length > 1 && args[1].equals("passive")) {
                if (f == null || f.width() <= 0 || f.height() <= 0) throw new AssertionError("No live frame");
                SwingUtilities.invokeAndWait(() -> {
                    var pane = (JScrollPane)((BorderLayout)panel.getLayout()).getLayoutComponent(BorderLayout.CENTER);
                    var canvas = (Container)pane.getViewport().getView();
                    for (Component c : canvas.getComponents()) {
                        if (c instanceof Canvas && c.isShowing() && c.getX() >= 22 && c.getY() >= 22) return;
                    }
                    throw new AssertionError("Missing or clipped live display");
                });
                return;
            }
            var process = ProcessHandle.current();
            long cpu = process.info().totalCpuDuration().orElseThrow().toMillis();
            long start = System.nanoTime();
            if (args.length > 1 && args[1].equals("animation")) {
                Thread.sleep(12000);
            } else {
                for (int i = 0; i < 100; i++) {
                    int direction = (i / 5) % 2 == 0 ? 1 : -1;
                    SwingUtilities.invokeAndWait(() -> scroll(direction));
                    Thread.sleep(100);
                }
            }
            if (latest.get().sequence() - f.sequence() < 10) throw new AssertionError("No sustained motion");
            double seconds = (System.nanoTime()-start)/1e9;
            cpu = process.info().totalCpuDuration().orElseThrow().toMillis()-cpu;
            System.out.printf("%.1f FPS over %.2f s, %.2f CPU cores%n",
                    (latest.get().sequence()-f.sequence())/seconds, seconds, cpu/1000.0/seconds);
        } finally {
            SwingUtilities.invokeAndWait(() -> {
                if (panel != null) panel.setWorkbenchActive(false);
                if (window != null) window.dispose();
            });
            video.close().get(5, TimeUnit.SECONDS);
        }
    }

    static void scroll(int direction) {
        var pane = (JScrollPane)((BorderLayout)panel.getLayout()).getLayoutComponent(BorderLayout.CENTER);
        var canvas = (Container)pane.getViewport().getView();
        var screen = java.util.Arrays.stream(canvas.getComponents()).filter(Canvas.class::isInstance)
                .findFirst().orElseThrow();
        if (!screen.isShowing()) throw new AssertionError("Device surface hidden");
        var event = new MouseWheelEvent(screen, MouseWheelEvent.MOUSE_WHEEL, System.currentTimeMillis(),
                0, screen.getWidth()/2, screen.getHeight()/2, 0, false,
                MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, direction);
        screen.dispatchEvent(event);
        if (!event.isConsumed()) throw new AssertionError("Wheel input ignored");
    }

    static void checkToolbar() {
        var header = (JPanel)((BorderLayout)panel.getLayout()).getLayoutComponent(BorderLayout.NORTH);
        var bar = (JPanel)((BorderLayout)header.getLayout()).getLayoutComponent(BorderLayout.SOUTH);
        for (int width : new int[]{180, 320, 400, 460, 520, 590}) {
            bar.setSize(width, 32);
            bar.doLayout();
            for (Component a : bar.getComponents()) {
                if (!a.isVisible()) continue;
                if (!new Rectangle(width, 32).contains(a.getBounds())) throw new AssertionError(a);
                for (Component b : bar.getComponents())
                    if (a != b && b.isVisible() && a.getBounds().intersects(b.getBounds()))
                        throw new AssertionError(a);
            }
            for (double scale : new double[]{1, 1.25, 1.5}) {
                var img = new BufferedImage((int)(width*scale), (int)(32*scale), BufferedImage.TYPE_INT_RGB);
                Graphics2D g = img.createGraphics();
                g.scale(scale,scale);
                bar.printAll(g);
                g.dispose();
                try { ImageIO.write(img,"png",new File("build/bar-"+width+"-"+scale+".png")); }
                catch (Exception ex) { throw new RuntimeException(ex); }
            }
        }
        window.validate();
    }
}
