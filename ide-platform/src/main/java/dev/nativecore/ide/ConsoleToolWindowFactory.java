package dev.nativecore.ide;

import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.ContentFactory;
import com.nativecore.ui.ConsoleIsland;
import com.nativecore.ui.NativeCoreTheme;
import org.jetbrains.annotations.NotNull;
import java.nio.file.Path;

public final class ConsoleToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow window) {
        NativeCoreTheme.initializeFonts();
        NativeCoreProjectService session = NativeCoreProjectService.get(project);
        ConsoleIsland panel = new ConsoleIsland(tab -> {
            if (tab == ConsoleIsland.Tab.LOGCAT && !session.serial().isBlank()) session.run(bridge -> bridge.action("logcat", session.serial()));
        }, text -> session.run(bridge -> bridge.terminalInput(text)),
            (columns, rows) -> session.run(bridge -> bridge.resizeTerminal(columns, rows)),
            collapsed -> window.hide(null),
            (file, line) -> {
                if (project.getBasePath() == null) return;
                var target = LocalFileSystem.getInstance().findFileByNioFile(Path.of(project.getBasePath()).resolve(file));
                if (target != null) new OpenFileDescriptor(project, target, Math.max(0, line - 1), 0).navigate(true);
            });
        session.attachConsole(panel);
        panel.setMetroControls(
            () -> session.run(bridge -> bridge.startMetro()),
            () -> session.run(bridge -> bridge.stopMetro()),
            () -> session.run(bridge -> bridge.reloadJs())
        );
        session.run(bridge -> bridge.startTerminal(panel.terminalColumns(), panel.terminalRows()));
        window.getContentManager().addContent(ContentFactory.getInstance().createContent(panel, "", false));
    }
}
