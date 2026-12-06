package dev.nativecore.ide;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.wm.ToolWindowManager;
import org.jetbrains.annotations.NotNull;

public final class NativeCoreActions {
    private NativeCoreActions() { }

    private abstract static class ProjectAction extends DumbAwareAction {
        @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }
        @Override public void update(@NotNull AnActionEvent event) { event.getPresentation().setEnabledAndVisible(event.getProject() != null); }
    }
    public static final class StartMetro extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { NativeCoreProjectService.get(event.getProject()).run(bridge -> bridge.startMetro()); }
    }
    public static final class StopMetro extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { NativeCoreProjectService.get(event.getProject()).run(bridge -> bridge.stopMetro()); }
    }
    public static final class RunAndroid extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            var session = NativeCoreProjectService.get(event.getProject()); session.run(bridge -> bridge.action("run_android", session.serial()));
        }
    }
    public static final class Reload extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { NativeCoreProjectService.get(event.getProject()).run(bridge -> bridge.reloadJs()); }
    }
    public static final class ClearCache extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { NativeCoreProjectService.get(event.getProject()).run(bridge -> bridge.action("clear_cache", "")); }
    }
    public static final class Doctor extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { NativeCoreProjectService.get(event.getProject()).run(bridge -> bridge.action("doctor", "")); }
    }
    public static final class DevMenu extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            var session = NativeCoreProjectService.get(event.getProject()); session.run(bridge -> bridge.action("dev_menu", session.serial()));
        }
    }
    public static final class ShowDevices extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { var window = ToolWindowManager.getInstance(event.getProject()).getToolWindow("Running Devices"); if (window != null) window.activate(null); }
    }
    public static final class ShowConsole extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { var window = ToolWindowManager.getInstance(event.getProject()).getToolWindow("NativeCore Console"); if (window != null) window.activate(null); }
    }
}
