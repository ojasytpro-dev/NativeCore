package dev.nativecore.ide;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.fileChooser.FileChooser;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.ide.trustedProjects.TrustedProjects;

import java.nio.file.Path;
import com.intellij.openapi.wm.ToolWindowManager;
import org.jetbrains.annotations.NotNull;

public final class NativeCoreActions {
    private NativeCoreActions() { }

    private abstract static class ProjectAction extends DumbAwareAction {
        @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }
        @Override public void update(@NotNull AnActionEvent event) { event.getPresentation().setEnabledAndVisible(event.getProject() != null); }
    }
    private abstract static class WorkspaceAction extends ProjectAction {
        @Override public void update(@NotNull AnActionEvent event) {
            super.update(event);
            if (event.getProject() != null) {
                event.getPresentation().setEnabled(TrustedProjects.isProjectTrusted(event.getProject()));
            }
        }
    }

    private abstract static class ExpoAction extends WorkspaceAction {
        @Override public void update(@NotNull AnActionEvent event) {
            super.update(event);
            if (event.getProject() != null && !ReactNativeWorkspace.of(event.getProject()).isExpo()) {
                event.getPresentation().setEnabledAndVisible(false);
            }
        }
    }

    public static final class StartExpoWeb extends ExpoAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            var session = NativeCoreProjectService.get(event.getProject());
            session.showConsole();
            session.run(bridge -> bridge.startExpoWeb());
        }
    }

    public static final class Prebuild extends ExpoAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            var project = event.getProject();
            if (Messages.showYesNoDialog(project,
                "Expo will regenerate the android and ios folders. Commit or back up native changes before continuing.",
                "Regenerate Expo Native Projects", "Regenerate", "Cancel",
                Messages.getWarningIcon()) != Messages.YES) return;
            var session = NativeCoreProjectService.get(project);
            session.showConsole();
            session.run(bridge -> bridge.action("prebuild_clean", ""));
        }
    }

    public static final class PackageScripts extends WorkspaceAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            var project = event.getProject();
            if (project.getBasePath() == null) return;
            var session = NativeCoreProjectService.get(project);
            session.engine().thenApplyAsync(bridge -> bridge.scripts(Path.of(project.getBasePath())))
                .thenAccept(scripts -> session.ui(() -> {
                    String[] names = scripts.keySet().stream().sorted().toArray(String[]::new);
                    if (names.length == 0) {
                        Messages.showInfoMessage(project, "No scripts found in package.json.", "Package Scripts");
                        return;
                    }
                    int index = Messages.showChooseDialog(project, "Choose a package.json script to run.",
                        "Package Scripts", Messages.getQuestionIcon(), names, names[0]);
                    if (index < 0) return;
                    session.showConsole();
                    session.run(bridge -> bridge.action("npm_script", "", names[index]));
                })).exceptionally(error -> { session.error(error); return null; });
        }
    }

    public static final class StopProjectTask extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            NativeCoreProjectService.get(event.getProject()).run(bridge -> bridge.action("stop_project_task", ""));
        }
    }

    public static final class Help extends DumbAwareAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            com.intellij.ide.BrowserUtil.browse("https://github.com/ojasytpro-dev/NativeCore#nativecore");
        }
    }

    public static final class CheckForUpdates extends DumbAwareAction {
        @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            NativeCoreUpdates.checkNow(event.getProject(), true);
        }
    }

    public static final class ConnectMetro extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            var project = event.getProject();
            var session = NativeCoreProjectService.get(project);
            String serial = session.requireDevice();
            if (serial == null) return;
            session.run(bridge -> bridge.action("metro_reverse", serial).thenRun(() -> session.ui(() ->
                Messages.showInfoMessage(project, "Device TCP port 8081 now points to Metro on this computer.", "Metro Connected"))));
        }
    }

    public static final class DeepLink extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            NativeCoreProjectService.get(event.getProject()).openDeepLink();
        }
    }

    public static final class InstallApk extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            var project = event.getProject();
            var session = NativeCoreProjectService.get(project);
            String serial = session.requireDevice();
            if (serial == null) return;
            FileChooser.chooseFile(FileChooserDescriptorFactory.createSingleFileDescriptor("apk"),
                project, null, file -> {
                    session.showConsole();
                    session.run(bridge -> bridge.action("install_apk", serial, file.getPath()));
                });
        }
    }

    public static final class StartMetro extends WorkspaceAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { var session = NativeCoreProjectService.get(event.getProject()); session.showConsole(); session.run(bridge -> bridge.startMetro()); }
    }
    public static final class StopMetro extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { NativeCoreProjectService.get(event.getProject()).run(bridge -> bridge.stopMetro()); }
    }
    public static final class RunAndroid extends WorkspaceAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            NativeCoreProjectService.get(event.getProject()).runAndroid();
        }
    }
    public static final class Reload extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            NativeCoreProjectService.get(event.getProject()).reloadJavaScript();
        }
    }
    public static final class Inspector extends WorkspaceAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            NativeCoreProjectService.get(event.getProject()).toggleInspector();
        }
    }
    public static final class ClearCache extends WorkspaceAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { var session = NativeCoreProjectService.get(event.getProject()); session.showConsole(); session.run(bridge -> bridge.action("clear_cache", "")); }
    }
    public static final class Doctor extends WorkspaceAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { var session = NativeCoreProjectService.get(event.getProject()); session.showConsole(); session.run(bridge -> bridge.action("doctor", "")); }
    }
    public static final class DevMenu extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            NativeCoreProjectService.get(event.getProject()).deviceAction("dev_menu");
        }
    }
    public static final class ShowDevices extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { var window = ToolWindowManager.getInstance(event.getProject()).getToolWindow("Running Devices"); if (window != null) window.activate(null); }
    }
    public static final class ShowDeviceManager extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { var window = ToolWindowManager.getInstance(event.getProject()).getToolWindow("Device Manager"); if (window != null) window.activate(null); }
    }
    public static final class ShowReactNative extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { var window = ToolWindowManager.getInstance(event.getProject()).getToolWindow("React Native"); if (window != null) window.activate(null); }
    }
    public static final class OpenDevTools extends WorkspaceAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            var session = NativeCoreProjectService.get(event.getProject());
            session.run(bridge -> bridge.action("open_devtools", session.serial()));
        }
    }
    public static final class ClearAppData extends WorkspaceAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            var session = NativeCoreProjectService.get(event.getProject());
            String serial = session.requireDevice();
            if (serial == null) return;
            session.run(bridge -> bridge.action("clear_app_data", serial));
        }
    }
    public static final class ReinstallDebug extends WorkspaceAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            var project = event.getProject();
            var session = NativeCoreProjectService.get(project);
            String target = session.requireDevice();
            if (target == null) return;
            session.run(bridge -> bridge.projectInfo().thenAccept(info -> session.ui(() -> {
                String id = info.androidPackage();
                if (id.isBlank()) {
                    session.error("Set the Android application ID in app.json or android/app/build.gradle first.");
                    return;
                }
                if (Messages.showYesNoDialog(project,
                        "Uninstall " + id + " from " + target + " and erase its app data?\n" +
                        "If the new build fails, the previous app will remain uninstalled.",
                        "Reinstall Debug App", "Uninstall and Rebuild", "Cancel",
                        Messages.getWarningIcon()) != Messages.YES) return;
                session.showConsole();
                session.run(api -> api.action("reinstall_debug", target, id));
            })));
        }
    }

    public static final class GradleClean extends WorkspaceAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) {
            var session = NativeCoreProjectService.get(event.getProject());
            session.showConsole();
            session.run(bridge -> bridge.action("gradle_clean", ""));
        }
    }
    public static final class ShowConsole extends ProjectAction {
        @Override public void actionPerformed(@NotNull AnActionEvent event) { var window = ToolWindowManager.getInstance(event.getProject()).getToolWindow("NativeCore Console"); if (window != null) window.activate(null); }
    }
}
