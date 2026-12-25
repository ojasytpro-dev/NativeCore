package com.nativecore.ui;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.*;
import nativecore.BackendBridge.*;

public class DevicePanelsSmoke {
    static JButton find(Container root, String tip) {
        for (Component c : root.getComponents()) {
            if (c instanceof JButton b && tip.equals(b.getToolTipText())) return b;
            if (c instanceof Container child) {
                JButton result = find(child,tip);
                if (result!=null) return result;
            }
        }
        return null;
    }

    static void layout(Container root) {
        root.doLayout();
        for (Component c : root.getComponents()) if (c instanceof Container child) layout(child);
    }

    static void render(JPanel panel,String file) {
        panel.setSize(380,680);
        layout(panel);
        layout(panel);
        var image = new BufferedImage(380,680,BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        panel.printAll(g);
        g.dispose();
        try { ImageIO.write(image,"png",Path.of("build",file+".png").toFile()); }
        catch (Exception ex) { throw new AssertionError(ex); }
    }

    public static void main(String[] args) throws Exception {
        Path home = Files.createTempDirectory("nativecore-test");
        var sdk = new SdkStatus("","adb","emulator","avdmanager",home.toString(),true);
        Path config = Files.createDirectory(home.resolve("Demo.avd")).resolve("config.ini");
        Files.write(config,List.of("hw.ramSize = 1024","other=true"));
        DeviceFiles.configure(sdk,"Demo",3072,"8G");
        if (!Files.readAllLines(config).equals(List.of("other=true","hw.ramSize=3072","disk.dataPartition.size=8G")))
            throw new AssertionError();
        Files.delete(config);
        Files.delete(config.getParent());
        Files.delete(home);
        SwingUtilities.invokeAndWait(() -> {
            NativeCoreTheme.install();
            Runnable noop = () -> {};
            int[] connects = {0};
            var panel = new DeviceStageIsland(() -> connects[0]++,noop,noop,noop,noop,noop,noop,noop,
                key -> {},(a,x,y) -> {},message -> {});
            panel.setEmbeddedChrome(true);
            panel.setWorkbenchActive(true);
            panel.setDevices(List.of(new Device("one","Pixel 10 API 36.1","emulator"),new Device("two","Test Phone","physical")));
            panel.connectOnlineDevice();
            if (connects[0]!=1) throw new AssertionError();
            find(panel,"two").doClick(0);
            if (!"two".equals(panel.selectedDeviceId())) throw new AssertionError();
            panel.setFrameInfo(new DeviceFrame(1080,2424,1,"Live"));
            render(panel,"running");
            find(panel,"Toggle Device Frame").doClick(0);
            find(panel,"Zoom in").doClick(0);
            find(panel,"Toggle Device Frame").doClick(0);
            var pane = (JScrollPane)((BorderLayout)panel.getLayout()).getLayoutComponent(BorderLayout.CENTER);
            var display = (Container)pane.getViewport().getView();
            for (int[] frame : new int[][]{{2424,1080},{1080,2424}}) {
                panel.setFrameInfo(new DeviceFrame(frame[0],frame[1],2,"Live"));
                layout(panel);
                layout(panel);
                Rectangle screen = display.getComponent(0).getBounds();
                if ((screen.width > screen.height) != (frame[0] > frame[1]) ||
                    screen.x < 22 || screen.y < 22 || screen.getMaxX() > panel.getWidth()-22 ||
                    Math.abs(screen.width/(double)screen.height-frame[0]/(double)frame[1]) > .025)
                    throw new AssertionError("Incorrect rotated bezel: "+screen);
            }
            find(panel,"Fit display").doClick(0);
            find(panel,"Close Test Phone").doClick(0);
            if (!"one".equals(panel.selectedDeviceId())) throw new AssertionError();
            panel.setWorkbenchActive(false);
            var data = new DeviceManagerPanel.State(sdk,List.of(new AvdInfo("Demo","Pixel 10","x86_64","",36,
                "36.1","16","pixel","1080x2424 @ 420dpi",2048,false,"one",0,"","","")),
                List.of(new DeviceInfo("two","Test Phone","usb","device","",0,false)),List.of());
            var manager = new DeviceManagerPanel((DeviceManagerPanel.Controller)java.lang.reflect.Proxy.newProxyInstance(
                DevicePanelsSmoke.class.getClassLoader(),new Class[]{DeviceManagerPanel.Controller.class},
                (proxy,method,params) -> {
                    if (!method.getName().equals("loadState")) throw new AssertionError();
                    ((java.util.function.Consumer<DeviceManagerPanel.State>)params[0]).accept(data);
                    return null;
                }));
            manager.refresh();
            SwingUtilities.invokeLater(() -> {
                render(manager,"manager");
                if (find(manager,"Stop")==null) throw new AssertionError();
                find(manager,"Show physical devices").doClick(0);
                if (find(manager,"Stop")!=null) throw new AssertionError();
                System.out.println("Device panels OK");
            });
        });
    }
}
