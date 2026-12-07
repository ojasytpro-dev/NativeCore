package dev.nativecore.ide;

import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.content.ContentFactory;
import com.nativecore.ui.NativeCoreTheme;
import com.nativecore.ui.ReactNativePanel;
import nativecore.BackendBridge;
import org.jetbrains.annotations.NotNull;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * Registers the React Native & Expo workspace dashboard and package toolbox tool window.
 */
public final class ReactNativeToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        NativeCoreTheme.initializeFonts();
        NativeCoreProjectService session = NativeCoreProjectService.get(project);
        ReactNativePanel panel = new ReactNativePanel(new ReactNativePanel.Controller() {
            @Override
            public void loadProjectInfo(Consumer<BackendBridge.RnProjectInfo> onLoaded, Consumer<String> onError) {
                session.engine().thenCompose(BackendBridge::projectInfo).whenComplete((info, err) -> {
                    if (err != null) {
                        onError.accept(err.getCause() != null ? err.getCause().getMessage() : err.getMessage());
                    } else {
                        onLoaded.accept(info);
                    }
                });
            }

            @Override
            public void runAction(String actionId, String value) {
                switch (actionId) {
                    case "start_metro" -> {
                        session.showConsole();
                        session.run(BackendBridge::startMetro);
                    }
                    case "clear_cache" -> {
                        session.showConsole();
                        session.run(b -> b.action("clear_cache", ""));
                    }
                    case "run_android" -> {
                        String serial = session.requireDevice();
                        if (serial == null) return;
                        session.showConsole();
                        session.run(b -> b.action("run_android", serial));
                    }
                    case "reload_js" -> session.run(BackendBridge::reloadJs);
                    case "dev_menu" -> {
                        String serial = session.requireDevice();
                        if (serial != null) session.run(b -> b.action("dev_menu", serial));
                    }
                    case "open_devtools" -> session.run(b -> b.action("open_devtools", session.serial()));
                    case "clear_app_data" -> {
                        String serial = session.requireDevice();
                        if (serial != null) session.run(b -> b.action("clear_app_data", serial, value));
                    }
                    case "npm_script", "gradle_clean", "doctor" -> {
                        session.showConsole();
                        session.run(b -> b.action(actionId, "", value));
                    }
                    case "install_rn_pkg" -> {
                        session.showConsole();
                        session.run(b -> b.action("install_rn_pkg", "", value)
                            .thenRun(() -> session.ui(() -> session.refreshReactNative())));
                    }
                    default -> session.run(b -> b.action(actionId, session.serial(), value));
                }
            }

            @Override
            public void openConfigFile(String relativePath) {
                if (project.getBasePath() == null) return;
                var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(Path.of(project.getBasePath()).resolve(relativePath));
                if (file != null) {
                    new OpenFileDescriptor(project, file).navigate(true);
                } else {
                    session.error("File not found: " + relativePath);
                }
            }

            @Override
            public void openNewScreenWizard() {
                NewReactNativeFileAction.openWizardForProject(project, null);
            }

            @Override
            public void launchDeepLink(String defaultScheme) {
                String serial = session.requireDevice();
                if (serial == null) return;
                String initial = (defaultScheme == null || defaultScheme.isBlank()) ? "myapp://" : (defaultScheme + "://");
                String uri = Messages.showInputDialog(project,
                    "Enter an Expo Router / app deep-link URI to launch on " + serial + ":",
                    "Launch React Native Deep Link",
                    Messages.getQuestionIcon(),
                    initial,
                    null);
                if (uri != null && !uri.isBlank()) {
                    session.run(b -> b.action("deep_link", serial, uri.trim()));
                }
            }
        });

        session.attachReactNative(panel);
        var content = ContentFactory.getInstance().createContent(panel, "", false);
        toolWindow.getContentManager().addContent(content);
    }
}
