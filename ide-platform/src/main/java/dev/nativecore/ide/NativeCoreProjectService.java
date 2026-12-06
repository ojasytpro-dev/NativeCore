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
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.nativecore.ui.ConsoleIsland;
import com.nativecore.ui.DeviceStageIsland;
import com.nativecore.ui.NativeCoreTheme;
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
    private final CompletableFuture<BackendBridge> engine;
    private ConsoleIsland console;
    private DeviceStageIsland devices;
    private final javax.swing.Timer inspectTimer;
    private long inspectedRevision;

    public NativeCoreProjectService(Project project) {
        this.project = project;
        inspectTimer = new javax.swing.Timer(250, event -> updateInspectedDocument());
        inspectTimer.setRepeats(false);
        EditorFactory.getInstance().getEventMulticaster().addDocumentListener(new DocumentListener() {
            @Override public void documentChanged(DocumentEvent event) { ui(() -> inspectTimer.restart()); }
        }, this);
        project.getMessageBus().connect(this).subscribe(FileEditorManagerListener.FILE_EDITOR_MANAGER, new FileEditorManagerListener() {
            @Override public void selectionChanged(FileEditorManagerEvent event) { ui(() -> inspectTimer.restart()); }
        });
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
                ready.onDeviceFrame(frame -> ui(() -> { if (devices != null) devices.setFrameInfo(frame); }));
                ready.onVideoStatus(status -> ui(() -> {
                    String value = status == null ? "" : status.toLowerCase(Locale.ROOT);
                    if (devices != null && (value.contains("error") || value.contains("failed") || value.contains("disconnected"))) {
                        devices.setStatus(DeviceStageIsland.StageState.OFFLINE, "Disconnected");
                    }
                }));
                return ready;
            } catch (Exception failure) {
                if (bridge != null) bridge.closeAsync();
                throw new java.util.concurrent.CompletionException(failure);
            }
        });
        engine.whenComplete((bridge, failure) -> { if (disposed.get() && bridge != null) bridge.closeAsync(); });
    }

    public static NativeCoreProjectService get(Project project) { return project.getService(NativeCoreProjectService.class); }
    CompletableFuture<BackendBridge> engine() { return engine; }
    String serial() { return devices == null || devices.selectedDeviceId() == null ? "" : devices.selectedDeviceId(); }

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
        engine.thenCompose(bridge -> action.apply(bridge).thenApply(ignored -> (Void) null))
            .exceptionally(error -> { error(error); return null; });
    }

    void attachConsole(ConsoleIsland panel) { console = panel; }

    void attachDevices(DeviceStageIsland panel) {
        devices = panel;
        inspectTimer.restart();
        engine.thenAccept(bridge -> ui(() -> {
            panel.setAttachSurfaceHook(bridge::attachCanvas);
            panel.setDetachSurfaceHook(bridge::detachCanvas);
            panel.setSurfaceRepaintHook(bridge::requestCanvasRepaint);
            panel.setScreenshotSource(bridge::captureDeviceFrame);
            panel.setOnTextInput(bridge::text);
            panel.setOnClearCache(() -> run(api -> api.action("clear_cache", serial())));
            panel.setOnLaunchAvd(name -> run(api -> api.launchAvd(name).thenAccept(id -> refreshDevices())));
            refreshDevices();
        })).exceptionally(error -> { error(error); return null; });
    }

    private void updateInspectedDocument() {
        if (devices == null || disposed.get()) return;
        var editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
        long revision = ++inspectedRevision;
        if (editor == null) { devices.setInspectedNodes(java.util.List.of()); return; }
        String text = editor.getDocument().getText();
        CompletableFuture.supplyAsync(() -> RnCodeIntel.extractJsxTree(text)).thenAccept(nodes -> ui(() -> {
            if (revision == inspectedRevision && devices != null) devices.setInspectedNodes(nodes);
        }));
    }

    void refreshDevices() {
        if (devices == null) return;
        engine.thenAccept(bridge -> {
            bridge.devices().thenAccept(found -> ui(() -> { if (devices != null) devices.setDevices(found); }))
                .exceptionally(error -> { error(error); return null; });
            bridge.avds().thenAccept(found -> ui(() -> { if (devices != null) devices.setAvds(found); }))
                .exceptionally(error -> { error(error); return null; });
        }).exceptionally(error -> { error(error); return null; });
    }

    void connect() {
        String id = serial();
        if (id.isBlank()) { refreshDevices(); error("Select an online device or launch an AVD from the device selector."); return; }
        devices.setStatus(DeviceStageIsland.StageState.CONNECTING, "Connecting");
        run(bridge -> bridge.startStream(id).whenComplete((ignored, failure) -> {
            if (failure != null) ui(() -> devices.setStatus(DeviceStageIsland.StageState.OFFLINE, "Disconnected"));
        }));
    }

    @Override public void dispose() {
        disposed.set(true);
        javax.swing.SwingUtilities.invokeLater(() -> {
            inspectTimer.stop();
            if (devices != null) devices.setWorkbenchActive(false);
        });
        engine.thenAccept(BackendBridge::closeAsync);
    }
}
