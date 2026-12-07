package dev.nativecore.ide;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.ide.AppLifecycleListener;
import com.intellij.ide.ui.LafManager;
import com.intellij.ide.ui.laf.UIThemeLookAndFeelInfo;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.extensions.ExtensionPoint;
import com.intellij.openapi.extensions.impl.ExtensionComponentAdapter;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.StartupActivity;
import com.intellij.ui.EditorNotificationProvider;
import com.intellij.ui.EditorNotifications;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiPredicate;

/**
 * Configures NativeCore as a specialized React Native Studio IDE on launch:
 * auto-provisions Android/Metro/Web Run Configurations, initializes the Studio workspace layout,
 * locks New Project wizards to React Native/Expo, and strips generic JetBrains ads/promos.
 */
public final class NativeCoreStartupActivity implements StartupActivity.DumbAware, AppLifecycleListener {
    private static final BiPredicate<String, ExtensionComponentAdapter> KEEP_ONLY_NON_AD =
        (implClass, adapter) -> !isAdOrPromoClass(implClass);
    private static final AtomicBoolean PROMOS_STRIPPED = new AtomicBoolean();
    private static final AtomicBoolean ACTIONS_LOCKED = new AtomicBoolean();

    @Override public void appFrameCreated(@NotNull List<String> commandLineArgs) {
        stripGlobalPromotions();
    }

    @Override public void appStarted() {
        stripGlobalPromotions();
        lockNewProjectActions();
        ensureDefaultDarkTheme();
    }

    private static void ensureDefaultDarkTheme() {
        var app = ApplicationManager.getApplication();
        if (app == null || app.isHeadlessEnvironment()) return;
        PropertiesComponent props = PropertiesComponent.getInstance();
        if (props.getBoolean("nativecore.theme.init.v1", false)) return;
        props.setValue("nativecore.theme.init.v1", true);

        app.invokeLater(() -> {
            LafManager laf = LafManager.getInstance();
            if (laf == null) return;
            UIThemeLookAndFeelInfo current = laf.getCurrentUIThemeLookAndFeel();
            if (current != null && current.isDark()) return;
            UIThemeLookAndFeelInfo fallbackDark = null;
            for (UIThemeLookAndFeelInfo theme : kotlin.sequences.SequencesKt.asIterable(laf.getInstalledThemes())) {
                if (!theme.isDark()) continue;
                String name = theme.getName();
                if (name.contains("Islands") || name.equals("Dark")) {
                    laf.setCurrentLookAndFeel(theme, true);
                    laf.updateUI();
                    return;
                }
                if (fallbackDark == null) fallbackDark = theme;
            }
            if (fallbackDark != null) {
                laf.setCurrentLookAndFeel(fallbackDark, true);
                laf.updateUI();
            }
        });
    }

    @Override public void runActivity(@NotNull Project project) {
        stripGlobalPromotions();
        lockNewProjectActions();
        if (project.isDisposed()) return;

        EditorNotificationProvider.EP_NAME.getPoint(project).unregisterExtensions(KEEP_ONLY_NON_AD, false);
        ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed()) return;
            EditorNotifications.getInstance(project).updateAllNotifications();
            ensureReactNativeRunConfigurations(project);
        });
    }

    private static void ensureReactNativeRunConfigurations(@NotNull Project project) {
        String base = project.getBasePath();
        if (base == null || !Files.isRegularFile(Path.of(base, "package.json"))) return;

        RunManager runManager = RunManager.getInstance(project);
        var type = ConfigurationTypeUtil.findConfigurationType(ReactNativeConfigurationType.class);
        var existing = runManager.getConfigurationSettingsList(type);
        if (!existing.isEmpty()) return;

        var factory = type.getConfigurationFactories()[0];
        var androidSettings = runManager.createConfiguration("React Native: Android", factory);
        if (androidSettings.getConfiguration() instanceof ReactNativeConfigurationType.ReactNativeRunConfiguration rc) {
            rc.setMode(ReactNativeConfigurationType.Mode.ANDROID);
        }
        runManager.addConfiguration(androidSettings);

        var metroSettings = runManager.createConfiguration("Metro Bundler", factory);
        if (metroSettings.getConfiguration() instanceof ReactNativeConfigurationType.ReactNativeRunConfiguration rc) {
            rc.setMode(ReactNativeConfigurationType.Mode.METRO);
        }
        runManager.addConfiguration(metroSettings);

        if (Files.isRegularFile(Path.of(base, "app.json"))) {
            var webSettings = runManager.createConfiguration("Expo Web", factory);
            if (webSettings.getConfiguration() instanceof ReactNativeConfigurationType.ReactNativeRunConfiguration rc) {
                rc.setMode(ReactNativeConfigurationType.Mode.WEB);
            }
            runManager.addConfiguration(webSettings);
        }

        if (runManager.getSelectedConfiguration() == null) {
            runManager.setSelectedConfiguration(androidSettings);
        }
    }

    static void stripGlobalPromotions() {
        if (!PROMOS_STRIPPED.compareAndSet(false, true)) return;
        PropertiesComponent.getInstance().setValue("ignore.plugins.suggestion", true);
        unregisterFromAppPoint("com.intellij.welcomeTabFactory");
        unregisterFromAppPoint("com.intellij.startPagePromoter");
        unregisterFromAppPoint("com.intellij.interactiveCourseFactory");
        unregisterFromAppPoint("com.intellij.tipAndTrickPromotionFactory");
    }

    private static void unregisterFromAppPoint(String epName) {
        ExtensionPoint<Object> point = ApplicationManager.getApplication().getExtensionArea().getExtensionPointIfRegistered(epName);
        if (point != null) {
            point.unregisterExtensions(KEEP_ONLY_NON_AD, false);
        }
    }

    private static void lockNewProjectActions() {
        if (!ACTIONS_LOCKED.compareAndSet(false, true)) return;
        ActionManager actions = ActionManager.getInstance();
        AnAction rnWizard = actions.getAction("WelcomeScreen.CreateNewProject");
        if (rnWizard != null) {
            for (String id : List.of("NewProject", "WelcomeScreen.DefaultNewProjectAction")) {
                AnAction existing = actions.getAction(id);
                if (existing != null && !(existing instanceof NewReactNativeProjectAction)) {
                    actions.replaceAction(id, new NewReactNativeProjectAction());
                }
            }
        }
        for (String clutter : List.of("ProductivityGuide", "Help.JetBrainsTV", "WhatsNewAction", "CompileDirty")) {
            if (actions.getAction(clutter) != null) {
                actions.unregisterAction(clutter);
            }
        }
    }

    private static boolean isAdOrPromoClass(String className) {
        if (className == null) return false;
        return className.contains("PluginAdvertiser")
            || className.contains("Ultimate")
            || className.contains("TechInsightsLabPromoter")
            || className.endsWith(".LearnIdeTabFactory")
            || className.endsWith(".PluginsTabFactory")
            || className.contains("JBAcademyInteractiveCourse")
            || className.contains("Trial");
    }
}
