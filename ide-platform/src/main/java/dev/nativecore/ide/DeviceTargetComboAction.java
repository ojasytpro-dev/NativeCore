package dev.nativecore.ide;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.ex.ComboBoxAction;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.wm.ToolWindowManager;
import nativecore.BackendBridge;
import org.jetbrains.annotations.NotNull;
import javax.swing.*;

/**
 * Top IDE toolbar dropdown for picking active Android ADB devices or launching C++20 AVDs directly.
 */
public final class DeviceTargetComboAction extends ComboBoxAction implements DumbAware {
    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null) {
            e.getPresentation().setEnabledAndVisible(false);
            return;
        }
        e.getPresentation().setEnabledAndVisible(true);
        e.getPresentation().setText(NativeCoreProjectService.get(project).toolbarDeviceLabel());
        e.getPresentation().setIcon(IconLoader.getIcon("/icons/smartphone.svg", DeviceTargetComboAction.class));
        e.getPresentation().setDescription("Select Android device or launch emulator via C++ DeviceManager");
    }

    @Override
    protected @NotNull DefaultActionGroup createPopupActionGroup(@NotNull JComponent button, @NotNull com.intellij.openapi.actionSystem.DataContext context) {
        DefaultActionGroup group = new DefaultActionGroup();
        Project project = com.intellij.openapi.actionSystem.CommonDataKeys.PROJECT.getData(context);
        if (project == null) return group;

        NativeCoreProjectService session = NativeCoreProjectService.get(project);
        session.refreshDevices();
        var online = session.cachedDevices();
        var avds = session.cachedAvds();

        if (!online.isEmpty()) {
            group.addSeparator("Connected Devices");
            for (BackendBridge.Device dev : online) {
                group.add(new AnAction(dev.label(avds) + " (" + dev.id() + ")", "Connect Running Devices to " + dev.id(),
                    IconLoader.getIcon("/icons/android.svg", DeviceTargetComboAction.class)) {
                    @Override public void actionPerformed(@NotNull AnActionEvent e) {
                        session.connectSerial(dev.id());
                    }
                });
            }
        }

        var stopped = avds.stream().filter(a -> online.stream().noneMatch(a::matches)).toList();
        if (!stopped.isEmpty()) {
            group.addSeparator("Android Virtual Devices");
            for (var avd : stopped) {
                String avdName = avd.name();
                String label = avd.label();
                group.add(new AnAction("Launch " + label + (avdName.equals(label) ? "" : " (" + avdName + ")"), "Boot emulator docked in Running Devices",
                    IconLoader.getIcon("/icons/play.svg", DeviceTargetComboAction.class)) {
                    @Override public void actionPerformed(@NotNull AnActionEvent e) {
                        session.launchAndConnectAvd(avdName);
                    }
                });
            }
        }

        group.addSeparator();
        group.add(new AnAction("Open Device Manager", "Create, wipe, cold-boot, or manage Android AVDs",
            IconLoader.getIcon("/icons/android.svg", DeviceTargetComboAction.class)) {
            @Override public void actionPerformed(@NotNull AnActionEvent e) {
                var w = ToolWindowManager.getInstance(project).getToolWindow("Device Manager");
                if (w != null) w.activate(null, true);
            }
        });
        group.add(new AnAction("Open Running Devices", "Focus live framebuffer viewport",
            IconLoader.getIcon("/icons/smartphone.svg", DeviceTargetComboAction.class)) {
            @Override public void actionPerformed(@NotNull AnActionEvent e) {
                var w = ToolWindowManager.getInstance(project).getToolWindow("Running Devices");
                if (w != null) w.activate(null, true);
            }
        });
        group.add(new AnAction("Refresh Devices", "Rescan ADB and AVDs via C++ DeviceManager",
            IconLoader.getIcon("/icons/refresh.svg", DeviceTargetComboAction.class)) {
            @Override public void actionPerformed(@NotNull AnActionEvent e) {
                session.refreshDevices();
            }
        });
        return group;
    }
}
