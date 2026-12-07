package dev.nativecore.ide;

import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.openapi.wm.ToolWindowManager;
import com.nativecore.ui.DeviceManagerPanel;
import nativecore.BackendBridge;
import org.jetbrains.annotations.NotNull;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Registers the NativeCore Android Device Manager tool window backed by C++20 JNI.
 */
public final class DeviceManagerToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        NativeCoreProjectService service = NativeCoreProjectService.get(project);
        DeviceManagerPanel panel = new DeviceManagerPanel(new DeviceManagerPanel.Controller() {
            @Override
            public void loadState(Consumer<DeviceManagerPanel.State> onLoaded, Consumer<String> onError) {
                BackendBridge bridge = service.bridgeNow();
                if (bridge == null) {
                    onError.accept("NativeCore backend starting...");
                    return;
                }
                CompletableFuture<BackendBridge.SdkStatus> sdkF = bridge.sdkStatus();
                CompletableFuture<java.util.List<BackendBridge.AvdInfo>> avdF = bridge.detailedAvds();
                CompletableFuture<java.util.List<BackendBridge.DeviceInfo>> devF = bridge.detailedDevices();
                CompletableFuture<java.util.List<BackendBridge.SystemImageInfo>> imgF = bridge.systemImages();
                CompletableFuture.allOf(sdkF, avdF, devF, imgF).whenComplete((ignored, err) -> {
                    if (err != null) {
                        onError.accept(err.getMessage());
                        return;
                    }
                    onLoaded.accept(new DeviceManagerPanel.State(
                        sdkF.join(), avdF.join(), devF.join(), imgF.join()
                    ));
                });
            }

            @Override
            public CompletableFuture<String> launchAvd(String avdName, boolean coldBoot, boolean docked) {
                BackendBridge bridge = service.bridgeNow();
                if (bridge == null) return CompletableFuture.failedFuture(new IllegalStateException("Backend starting"));
                return bridge.launchAvd(avdName, coldBoot, docked);
            }

            @Override
            public CompletableFuture<Void> stopEmulator(String serial) {
                BackendBridge bridge = service.bridgeNow();
                if (bridge == null) return CompletableFuture.failedFuture(new IllegalStateException("Backend starting"));
                return bridge.stopEmulator(serial);
            }

            @Override
            public CompletableFuture<Void> wipeAvd(String avdName) {
                BackendBridge bridge = service.bridgeNow();
                if (bridge == null) return CompletableFuture.failedFuture(new IllegalStateException("Backend starting"));
                return bridge.wipeAvd(avdName);
            }

            @Override
            public CompletableFuture<Void> createAvd(String avdName, String systemImagePkg, String deviceProfile) {
                BackendBridge bridge = service.bridgeNow();
                if (bridge == null) return CompletableFuture.failedFuture(new IllegalStateException("Backend starting"));
                return bridge.createAvd(avdName, systemImagePkg, deviceProfile);
            }

            @Override
            public CompletableFuture<Void> deleteAvd(String avdName) {
                BackendBridge bridge = service.bridgeNow();
                if (bridge == null) return CompletableFuture.failedFuture(new IllegalStateException("Backend starting"));
                return bridge.deleteAvd(avdName);
            }

            @Override
            public void openInRunningDevices(String serial) {
                com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater(() -> {
                    ToolWindow running = ToolWindowManager.getInstance(project).getToolWindow("Running Devices");
                    if (running != null) {
                        running.activate(null, true);
                    }
                    service.connectSerial(serial);
                });
            }
        });

        service.attachDeviceManager(panel);
        var content = toolWindow.getContentManager().getFactory().createContent(panel, "", false);
        toolWindow.getContentManager().addContent(content);
    }
}
