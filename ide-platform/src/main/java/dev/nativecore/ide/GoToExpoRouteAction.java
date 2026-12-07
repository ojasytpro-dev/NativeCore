package dev.nativecore.ide;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.vfs.LocalFileSystem;
import nativecore.BackendBridge;
import org.jetbrains.annotations.NotNull;
import javax.swing.*;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Navigate -> Expo Route... popup that searches all resolved Expo Router URLs and jumps straight to the screen file.
 */
public final class GoToExpoRouteAction extends DumbAwareAction {
    private record RouteEntry(String routePath, String file, String kind) {
        @Override public String toString() {
            return (routePath.isBlank() ? "/" : routePath) + "   (" + file + ")";
        }
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setEnabledAndVisible(e.getProject() != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null || project.getBasePath() == null) return;
        NativeCoreProjectService session = NativeCoreProjectService.get(project);

        session.engine().thenCompose(BackendBridge::routes).thenAccept(nodes -> session.ui(() -> {
            List<RouteEntry> entries = new ArrayList<>();
            flatten(nodes, entries);
            if (entries.isEmpty()) {
                session.error("No Expo Router screens found under app/ or src/app/.");
                return;
            }
            JBPopupFactory.getInstance()
                .createPopupChooserBuilder(entries)
                .setTitle("Go to Expo Route")
                .setRenderer(new DefaultListCellRenderer() {
                    @Override
                    public java.awt.Component getListCellRendererComponent(JList<?> list, Object val, int idx, boolean sel, boolean focus) {
                        super.getListCellRendererComponent(list, val, idx, sel, focus);
                        if (val instanceof RouteEntry r) {
                            setIcon(IconLoader.getIcon("/icons/route-screen.svg", GoToExpoRouteAction.class));
                            setText((r.routePath().isBlank() ? "/" : r.routePath()) + "   -   " + r.file());
                        }
                        return this;
                    }
                })
                .setItemChosenCallback(chosen -> {
                    session.previewRoute(chosen.routePath());
                    var vf = LocalFileSystem.getInstance().findFileByNioFile(Path.of(project.getBasePath()).resolve(chosen.file()));
                    if (vf != null) {
                        new OpenFileDescriptor(project, vf).navigate(true);
                    }
                })
                .createPopup()
                .showCenteredInCurrentWindow(project);
        })).exceptionally(err -> { session.error(err); return null; });
    }

    private static void flatten(List<BackendBridge.RouteNode> nodes, List<RouteEntry> out) {
        for (var n : nodes) {
            if (!"group".equals(n.kind()) && !n.file().isBlank()) {
                out.add(new RouteEntry(n.path(), n.file(), n.kind()));
            }
            flatten(n.children(), out);
        }
    }
}
