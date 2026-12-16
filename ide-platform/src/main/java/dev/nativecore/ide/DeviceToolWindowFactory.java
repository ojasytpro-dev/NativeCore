package dev.nativecore.ide;

import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.ContentFactory;
import com.nativecore.ui.DeviceStageIsland;
import com.nativecore.ui.NativeCoreTheme;
import org.jetbrains.annotations.NotNull;
import java.awt.event.HierarchyEvent;

public final class DeviceToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        NativeCoreTheme.initializeFonts();
        NativeCoreProjectService session = NativeCoreProjectService.get(project);
        DeviceStageIsland panel = new DeviceStageIsland(session::connect,
            session::refreshDevices,
            session::disconnectPreview, session::refreshDevices,
            session::reloadJavaScript,
            () -> session.engine().thenAccept(bridge -> bridge.rotate()),
            () -> session.deviceAction("dev_menu"),
            () -> session.deviceAction("toggle_theme"),
            key -> session.engine().thenAccept(bridge -> { bridge.key(key, 0); bridge.key(key, 1); }),
            (action, x, y) -> session.engine().thenAccept(bridge -> bridge.touch(action, x, y)),
            telemetry -> { });
        panel.setEmbeddedChrome(true);
        panel.configureDock(() -> session.deviceAction("restart_avd"),
            () -> session.deviceAction("device_settings"), () -> toolWindow.hide(null));
        if (project.getBasePath() != null) {
            panel.configureProjectActions(java.nio.file.Path.of(project.getBasePath()), session::openDeepLink);
        }
        panel.addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0) {
                panel.setWorkbenchActive(panel.isShowing());
                if (panel.isShowing()) {
                    session.refreshDevices();
                    session.startDeviceMonitor();
                }
            }
        });
        panel.setOnInspectLine(line -> {
            var editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
            if (editor != null) {
                int index = Math.max(0, Math.min(editor.getDocument().getLineCount() - 1, line - 1));
                editor.getCaretModel().moveToOffset(editor.getDocument().getLineStartOffset(index));
                editor.getScrollingModel().scrollToCaret(ScrollType.CENTER);
            }
        });
        var content = ContentFactory.getInstance().createContent(panel, "", false);
        content.setDisposer(() -> panel.setWorkbenchActive(false));
        toolWindow.getContentManager().addContent(content);
        session.attachDevices(panel);
    }
}
