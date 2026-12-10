package dev.nativecore.ide;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.StatusBar;
import com.intellij.openapi.wm.StatusBarWidget;
import com.intellij.openapi.wm.StatusBarWidgetFactory;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.util.Consumer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import java.awt.event.MouseEvent;

/**
 * Displays live React Native / Expo framework, router, and active Android target in the bottom status bar.
 */
public final class NativeCoreStatusBarWidgetFactory implements StatusBarWidgetFactory {
    public static final String ID = "NativeCoreReactNativeStatus";

    @Override
    public @NotNull String getId() {
        return ID;
    }

    @Override
    public @NotNull String getDisplayName() {
        return "React Native & Expo Status";
    }

    @Override
    public boolean isAvailable(@NotNull Project project) {
        return ReactNativeWorkspace.of(project).isMobile();
    }

    @Override
    public @NotNull StatusBarWidget createWidget(@NotNull Project project) {
        return new RnStatusWidget(project);
    }

    @Override
    public void disposeWidget(@NotNull StatusBarWidget widget) {
        widget.dispose();
    }

    @Override
    public boolean canBeEnabledOn(@NotNull StatusBar statusBar) {
        return true;
    }

    private static final class RnStatusWidget implements StatusBarWidget, StatusBarWidget.TextPresentation {
        private final Project project;
        private StatusBar statusBar;
        private final javax.swing.Timer refresh = new javax.swing.Timer(3000, event -> refreshMetro());
        private volatile nativecore.BackendBridge.MetroStatus metro;
        private boolean checking;

        RnStatusWidget(Project project) {
            this.project = project;
        }

        @Override
        public @NotNull String ID() {
            return ID;
        }

        @Override
        public @NotNull WidgetPresentation getPresentation() {
            return this;
        }

        @Override
        public void install(@NotNull StatusBar statusBar) {
            this.statusBar = statusBar;
            NativeCoreProjectService.get(project).setStatusBarUpdater(() -> {
                if (this.statusBar != null) {
                    this.statusBar.updateWidget(ID);
                }
            });
            refresh.start();
            refreshMetro();
        }

        private void refreshMetro() {
            if (checking || statusBar == null || project.isDisposed()) return;
            checking = true;
            NativeCoreProjectService.get(project).engine().thenCompose(nativecore.BackendBridge::metroStatus)
                .whenComplete((status, failure) -> javax.swing.SwingUtilities.invokeLater(() -> {
                    checking = false;
                    metro = status;
                    if (statusBar != null) statusBar.updateWidget(ID);
                }));
        }

        @Override
        public void dispose() {
            refresh.stop();
            this.statusBar = null;
        }

        @Override
        public @NotNull String getText() {
            var current = metro;
            String bundler = current == null ? "Metro unavailable" :
                current.running() ? "Metro :" + current.port() : "Metro stopped";
            return NativeCoreProjectService.get(project).statusBarText() + " · " + bundler;
        }

        @Override
        public float getAlignment() {
            return 0.5f;
        }

        @Override
        public @Nullable String getTooltipText() {
            return "Toggle Metro logs";
        }

        @Override
        public @Nullable Consumer<MouseEvent> getClickConsumer() {
            return event -> {
                var console = ToolWindowManager.getInstance(project).getToolWindow("NativeCore Console");
                if (console != null) {
                    if (console.isVisible()) console.hide();
                    else console.activate(null, true);
                }
            };
        }
    }
}
