package dev.nativecore.ide;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.fileEditor.FileEditorManagerEvent;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.nativecore.ui.ConsoleIsland;
import com.nativecore.ui.DeviceManagerPanel;
import com.nativecore.ui.DeviceStageIsland;
import com.nativecore.ui.NativeCoreTheme;
import com.nativecore.ui.ReactNativePanel;
import com.nativecore.ui.RnCodeIntel;
import nativecore.BackendBridge;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/** Owns one project engine. It never blocks the event thread on process or socket I/O. */
@Service(Service.Level.PROJECT)
public final class NativeCoreProjectService implements Disposable {
    private final Project project;
    private final AtomicBoolean disposed = new AtomicBoolean();
    private final AtomicBoolean refreshInFlight = new AtomicBoolean();
    private volatile CompletableFuture<BackendBridge> engine;
    private ConsoleIsland console;
    private DeviceStageIsland devices;
    private DeviceManagerPanel deviceManager;
    private ReactNativePanel reactNative;
    private Runnable refreshRoutesHook = () -> {};
    private volatile Runnable statusBarUpdater = () -> {};
    private volatile BackendBridge.RnProjectInfo cachedProjectInfo;
    private volatile java.util.List<BackendBridge.Device> cachedDevices = java.util.List.of();
    private volatile java.util.List<BackendBridge.AvdInfo> cachedAvds = java.util.List.of();
    private final javax.swing.Timer inspectTimer;
    private long inspectedRevision;
    private final javax.swing.Timer metroTimer = new javax.swing.Timer(3000, event -> checkMetro());
    private volatile BackendBridge.MetroStatus metro;
    private boolean checkingMetro;
    private String previewSerial = "";
    private int connection;
    private boolean prepared;
    private final javax.swing.Timer deviceTimer = new javax.swing.Timer(2500, event -> pollDevices());
    private final java.util.Set<String> bridged = new java.util.HashSet<>();
    private boolean pollingDevices;

    void startDeviceMonitor() {
        if (disposed.get()) return;
        if (!deviceTimer.isRunning()) deviceTimer.start();
        pollDevices();
    }

    private void pollDevices() {
        if (pollingDevices || disposed.get()) return;
        boolean mobile = ReactNativeWorkspace.of(project).isMobile()
            && com.intellij.ide.trustedProjects.TrustedProjects.isProjectTrusted(project);
        if (!mobile && (devices == null || !devices.isShowing())) {
            deviceTimer.stop();
            return;
        }
        pollingDevices = true;
        int request = connection;
        engine().thenCompose(BackendBridge::devices).whenComplete((found, failure) -> ui(() -> {
            pollingDevices = false;
            if (failure != null) return;
            if (mobile) bridgeOnlineDevices(found);
            if (!found.equals(cachedDevices)) refreshDevices();
            if (devices != null && devices.isShowing() && request == connection) {
                devices.setDevices(found);
                devices.connectOnlineDevice();
            }
        }));
    }

    private void bridgeOnlineDevices(java.util.List<BackendBridge.Device> online) {
        bridged.removeIf(id -> online.stream().noneMatch(device -> id.equals(device.id())));
        for (var device : online) {
            String id = device.id();
            if (!bridged.add(id)) continue;
            engine().thenCompose(bridge -> bridge.action("metro_reverse", id))
                .exceptionally(failure -> {
                    // ADB may list a device before reverse is ready. Retry on the next scan.
                    ui(() -> bridged.remove(id));
                    return null;
                });
        }
    }

    BackendBridge.MetroStatus metroStatus() { return metro; }

    private void checkMetro() {
        if (checkingMetro || disposed.get()) return;
        checkingMetro = true;
        engine().thenCompose(BackendBridge::metroStatus).whenComplete((status, failure) -> ui(() -> {
            checkingMetro = false;
            metro = status;
            notifyStatusBar();
            if (status == null || previewSerial.isEmpty() || !previewSerial.equals(serial())) return;
            if (!status.running()) prepared = false;
            if (!status.running() || prepared) return;
            prepared = true;
            String target = previewSerial;
            run(bridge -> bridge.preparePreview(target, status.running()));
        }));
    }

    void disconnectPreview() {
        connection++;
        previewSerial = "";
        run(BackendBridge::stopStream);
    }

    public NativeCoreProjectService(Project project) {
        this.project = project;
        inspectTimer = new javax.swing.Timer(250, event -> updateInspectedDocument());
        inspectTimer.setRepeats(false);
    }

    // Toolbar text and status widgets must not start the process or load JNI.
    synchronized CompletableFuture<BackendBridge> engine() {
        if (disposed.get()) return CompletableFuture.failedFuture(new java.util.concurrent.CancellationException());
        if (engine != null) return engine;
        engine = CompletableFuture.supplyAsync(() -> {
            NativeCorePaths.configure();
            BackendBridge bridge = null;
            try {
                bridge = new BackendBridge();
                if (project.getBasePath() == null) throw new IllegalStateException("Open a workspace folder first");
                bridge.openWorkspace(Path.of(project.getBasePath())).join();
                if (disposed.get()) throw new java.util.concurrent.CancellationException();
                BackendBridge ready = bridge;
                ready.onLogs(log -> ui(() -> {
                    if (console == null) return;
                    switch (log.channel()) {
                        case "metro" -> console.appendMetro(log.level(), log.text());
                        case "terminal" -> console.appendTerminal(log.text());
                        default -> console.appendLogcat(log.level(), log.text());
                    }
                }), this::error);
                // The JNI bridge already coalesces frame notifications onto Swing's event thread.
                ready.onDeviceFrame(frame -> {
                    if (!disposed.get() && devices != null) devices.setFrameInfo(frame);
                });
                ready.onVideoStatus(status -> ui(() -> {
                    String value = status == null ? "" : status.toLowerCase(Locale.ROOT);
                    if (devices != null && (value.contains("error") || value.contains("failed") || value.contains("disconnected"))) {
                        previewSerial = "";
                        devices.setStatus(DeviceStageIsland.StageState.OFFLINE, "Disconnected");
                    }
                    notifyStatusBar();
                }));
                ready.projectInfo().thenAccept(info -> {
                    cachedProjectInfo = info;
                    ui(this::notifyStatusBar);
                });
                return ready;
            } catch (Exception failure) {
                if (bridge != null) bridge.closeAsync();
                throw new java.util.concurrent.CompletionException(failure);
            }
        });
        engine.whenComplete((bridge, failure) -> ui(() -> {
            notifyStatusBar();
            if (bridge != null && ReactNativeWorkspace.of(project).isMobile()) {
                metroTimer.start();
                startDeviceMonitor();
                checkMetro();
            }
        }));
        return engine;
    }

    public static NativeCoreProjectService get(Project project) { return project.getService(NativeCoreProjectService.class); }
    boolean engineStarted() { return engine != null; }
    BackendBridge bridgeNow() { return engine == null ? null : engine.getNow(null); }
    String serial() { return devices == null || devices.selectedDeviceId() == null ? "" : devices.selectedDeviceId(); }

    String requireDevice() {
        String id = serial();
        if (!id.isBlank()) return id;
        var window = ToolWindowManager.getInstance(project).getToolWindow("Running Devices");
        if (window != null) window.activate(null);
        error("Select an online Android device in Running Devices.");
        return null;
    }

    void deviceAction(String action) {
        String target = requireDevice();
        if (target != null) run(bridge -> bridge.action(action, target));
    }

    void openDeepLink() {
        String target = requireDevice();
        if (target == null) return;
        var uri = com.intellij.openapi.ui.Messages.showInputDialog(project,
            "Enter the app link or custom-scheme URL.", "Open Android Deep Link",
            com.intellij.openapi.ui.Messages.getQuestionIcon());
        if (uri != null && !uri.isBlank()) run(bridge -> bridge.action("deep_link", target, uri.trim()));
    }

    void runAndroid() {
        showConsole();
        String selected = serial();
        run(bridge -> bridge.devices().thenCompose(online -> {
            if (!selected.isBlank() && online.stream().anyMatch(device -> device.id().equals(selected))) {
                return bridge.action("run_android", selected).whenComplete((v, err) -> ui(this::checkMetro));
            }
            if (selected.isBlank() && online.size() == 1) {
                String target = online.getFirst().id();
                ui(() -> connectSerial(target));
                return bridge.action("run_android", target).whenComplete((v, err) -> ui(this::checkMetro));
            }
            ui(() -> {
                var window = ToolWindowManager.getInstance(project).getToolWindow("Running Devices");
                if (window != null) window.activate(null);
                refreshDevices();
                error(online.isEmpty() ? "Start an emulator or connect an Android device."
                    : "Select the Android device you want to run the app on.");
            });
            return CompletableFuture.completedFuture(null);
        }));
    }

    void showConsole() {
        var window = ToolWindowManager.getInstance(project).getToolWindow("NativeCore Console");
        if (window != null) window.show(() -> {
            if (console != null) console.selectTab(ConsoleIsland.Tab.METRO);
        });
    }

    void toggleInspector() {
        var window = ToolWindowManager.getInstance(project).getToolWindow("Running Devices");
        if (window != null) window.activate(() -> {
            if (devices != null) devices.toggleInspector();
        });
    }

    void reloadJavaScript() {
        com.intellij.openapi.fileEditor.FileDocumentManager.getInstance().saveAllDocuments();
        run(BackendBridge::reloadJs);
    }

    void ui(Runnable action) {
        ApplicationManager.getApplication().invokeLater(() -> { if (!disposed.get() && !project.isDisposed()) action.run(); });
    }

    void error(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) cause = cause.getCause();
        error(cause.getMessage() == null ? cause.toString() : cause.getMessage());
    }
    void error(String message) {
        ui(() -> NotificationGroupManager.getInstance().getNotificationGroup("NativeCore")
            .createNotification(message, NotificationType.ERROR).notify(project));
    }

    void run(Function<BackendBridge, CompletableFuture<?>> action) {
        engine().thenCompose(bridge -> action.apply(bridge).thenApply(ignored -> (Void) null))
            .exceptionally(error -> { error(error); return null; });
    }

    void attachConsole(ConsoleIsland panel) { console = panel; }

    void attachDeviceManager(DeviceManagerPanel panel) {
        deviceManager = panel;
        engine().thenAccept(ignored -> ui(() -> {
            if (deviceManager != null) deviceManager.refresh();
        }));
    }

    void attachReactNative(ReactNativePanel panel) {
        reactNative = panel;
        engine().thenAccept(ignored -> ui(() -> {
            if (reactNative != null) reactNative.refresh();
        }));
    }

    void setRefreshRoutesHook(Runnable hook) {
        this.refreshRoutesHook = hook != null ? hook : () -> {};
    }

    void refreshReactNative() {
        if (reactNative != null) {
            engine().thenAccept(ignored -> ui(() -> { if (reactNative != null) reactNative.refresh(); }));
        }
        ui(refreshRoutesHook);
    }

    void previewRoute(String routePath) {
        if (devices != null) {
            ui(() -> devices.launchRoutePreview(routePath));
        }
    }

    private void installInspectorListeners() {
        EditorFactory.getInstance().getEventMulticaster().addDocumentListener(new DocumentListener() {
            @Override public void documentChanged(DocumentEvent event) {
                if (devices == null || !devices.isInspectorVisible()) return;
                var editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
                if (editor != null && editor.getDocument() == event.getDocument()) inspectTimer.restart();
            }
        }, this);
        project.getMessageBus().connect(this).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, new FileEditorManagerListener() {
            @Override public void selectionChanged(FileEditorManagerEvent event) { ui(() -> inspectTimer.restart()); }
        });
    }

    void attachDevices(DeviceStageIsland panel) {
        if (devices == null) installInspectorListeners();
        devices = panel;
        panel.setOnInspectorVisibilityChanged(open -> {
            if (open) inspectTimer.restart();
            else {
                inspectTimer.stop();
                inspectedRevision++;
            }
        });
        engine().thenAccept(bridge -> ui(() -> {
            panel.setAttachSurfaceHook(bridge::attachCanvas);
            panel.setDetachSurfaceHook(bridge::detachCanvas);
            panel.setSurfaceRepaintHook(bridge::requestCanvasRepaint);
            panel.setScreenshotSource(bridge::captureDeviceFrame);
            panel.setOnWheel(bridge::wheel);
            panel.setOnTextInput(bridge::text);
            panel.setOnClearCache(() -> run(api -> api.action("clear_cache", serial())));
            panel.setOnOpenDeviceManager(() -> {
                var window = ToolWindowManager.getInstance(project).getToolWindow("Device Manager");
                if (window != null) window.activate(null, true);
            });
            panel.setOnConnectAdbTarget(target -> {
                panel.setStatus(DeviceStageIsland.StageState.CONNECTING, "Connecting ADB...");
                run(api -> api.connectAdb(target).whenComplete((ignored, err) -> ui(() -> {
                    if (err == null) connectSerial(target);
                    else panel.setStatus(DeviceStageIsland.StageState.OFFLINE, "Connection failed");
                    refreshDevices();
                })));
            });
            panel.setOnStopEmulator(serial -> {
                panel.setStatus(DeviceStageIsland.StageState.OFFLINE, "Stopping...");
                run(api -> api.stopEmulator(serial).whenComplete((ignored, err) -> refreshDevices()));
            });
            panel.setOnLaunchAvd(this::launchAndConnectAvd);
            refreshDevices();
        })).exceptionally(error -> { error(error); return null; });
    }

    private void updateInspectedDocument() {
        if (devices == null || !devices.isInspectorVisible() || disposed.get()) return;
        var editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        long revision = ++inspectedRevision;
        if (editor == null) { devices.setInspectedNodes(java.util.List.of()); return; }
        String text = editor.getDocument().getText();
        CompletableFuture.supplyAsync(() -> RnCodeIntel.extractJsxTree(text)).thenAccept(nodes -> ui(() -> {
            if (revision == inspectedRevision && devices != null) devices.setInspectedNodes(nodes);
        }));
    }

    void refreshDevices() {
        if (!refreshInFlight.compareAndSet(false, true)) return;
        if (deviceManager != null) {
            engine().thenAccept(ignored -> ui(() -> { if (deviceManager != null) deviceManager.refresh(); }));
        }
        engine().thenAccept(bridge -> {
            CompletableFuture<Void> f1 = bridge.sdkStatus().thenAccept(sdk -> ui(() -> {
                if (devices != null) devices.setSdkStatus(sdk);
            })).exceptionally(error -> null);
            CompletableFuture<Void> f2 = bridge.devices().thenAccept(found -> ui(() -> {
                cachedDevices = java.util.List.copyOf(found);
                if (devices != null) devices.setDevices(found);
                notifyStatusBar();
            })).exceptionally(error -> { error(error); return null; });
            CompletableFuture<Void> f3 = bridge.detailedAvds().thenAccept(detailed -> ui(() -> {
                cachedAvds = java.util.List.copyOf(detailed);
                if (devices != null) devices.syncDetailedAvds(bridge, cachedAvds);
                notifyStatusBar();
            })).exceptionally(error -> { error(error); return null; });
            CompletableFuture.allOf(f1, f2, f3).whenComplete((v, e) -> refreshInFlight.set(false));
        }).exceptionally(error -> { refreshInFlight.set(false); error(error); return null; });
    }

    void launchAndConnectAvd(String avdName) {
        var window = ToolWindowManager.getInstance(project).getToolWindow("Running Devices");
        if (window != null) window.activate(null, true);
        if (devices != null) {
            ui(() -> devices.setStatus(DeviceStageIsland.StageState.CONNECTING, "Booting AVD..."));
        }
        run(api -> api.launchAvd(avdName).whenComplete((id, err) -> {
            refreshDevices();
            if (err != null) {
                ui(() -> {
                    if (devices != null) devices.setStatus(DeviceStageIsland.StageState.OFFLINE, "Boot Failed");
                });
            } else if (id != null && !id.isBlank()) {
                ui(() -> connectSerial(id));
            }
        }));
    }

    java.util.List<BackendBridge.Device> cachedDevices() { return cachedDevices; }
    java.util.List<BackendBridge.AvdInfo> cachedAvds() { return cachedAvds; }
    void setStatusBarUpdater(Runnable updater) { this.statusBarUpdater = updater != null ? updater : () -> {}; }
    private void notifyStatusBar() { statusBarUpdater.run(); }

    String toolbarDeviceLabel() {
        String id = serial();
        if (!id.isBlank()) {
            for (var d : cachedDevices) {
                if (id.equals(d.id())) return d.label(cachedAvds);
            }
            return id;
        }
        if (!cachedDevices.isEmpty()) return cachedDevices.get(0).label(cachedAvds);
        if (!cachedAvds.isEmpty()) return cachedAvds.get(0).label() + " (AVD)";
        return "Android Device";
    }

    String statusBarText() {
        var info = cachedProjectInfo;
        String stack = (info == null ? ReactNativeWorkspace.of(project).isExpo() : info.expo()) ? "Expo" : "Bare RN";
        String target = serial();
        if (!target.isBlank()) target = toolbarDeviceLabel();
        if (target.isBlank() && !cachedDevices.isEmpty()) target = cachedDevices.get(0).label(cachedAvds);
        if (target.isBlank()) target = cachedAvds.isEmpty() ? "No device" : cachedAvds.get(0).label();
        return stack + " · " + target;
    }

    String statusBarTooltip() {
        var info = cachedProjectInfo;
        if (info == null) return "Click to open NativeCore React Native Toolbox";
        return info.name() + " (" + (info.expo() ? "Expo " + info.expoVersion() : "React Native " + info.reactNativeVersion())
            + ") · Android ID: " + (info.androidPackage().isBlank() ? "not set" : info.androidPackage())
            + " · Click to open React Native Toolbox";
    }

    void connectSerial(String id) {
        if (id == null || id.isBlank()) {
            connect();
            return;
        }
        var window = ToolWindowManager.getInstance(project).getToolWindow("Running Devices");
        if (window == null) return;
        int request = ++connection;
        window.activate(() -> run(bridge -> bridge.devices().thenAccept(found -> ui(() -> {
            if (devices == null || request != connection) return;
            if (found.stream().noneMatch(device -> device.id().equals(id))) {
                error("Android device " + id + " is offline.");
                return;
            }
            devices.setDevices(found);
            devices.selectDevice(id);
            connect();
        }))), true);
    }

    void connect() {
        String id = serial();
        if (id.isBlank()) {
            String avd = devices != null ? devices.selectedAvdName() : null;
            if (avd != null && !avd.isBlank()) {
                launchAndConnectAvd(avd);
                return;
            }
            refreshDevices();
            error("No online Android device or AVD selected. Open Device Manager or connect wireless ADB.");
            return;
        }
        devices.setStatus(DeviceStageIsland.StageState.CONNECTING, "Connecting");
        int request = ++connection;
        previewSerial = "";
        run(bridge -> bridge.startStream(id).whenComplete((ignored, failure) -> ui(() -> {
            if (request != connection) return;
            if (failure != null) {
                devices.setStatus(DeviceStageIsland.StageState.OFFLINE, "Disconnected");
                return;
            }
            if (id.startsWith("emulator-") && ReactNativeWorkspace.of(project).isMobile()
                    && com.intellij.ide.trustedProjects.TrustedProjects.isProjectTrusted(project)) {
                previewSerial = id;
                prepared = false;
                checkMetro();
            }
        })));
    }

    @Override public synchronized void dispose() {
        disposed.set(true);
        javax.swing.SwingUtilities.invokeLater(() -> {
            inspectTimer.stop();
            metroTimer.stop();
            deviceTimer.stop();
            if (devices != null) devices.setWorkbenchActive(false);
        });
        if (engine != null) engine.thenAccept(BackendBridge::closeAsync);
    }
}
