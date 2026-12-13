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
        var app = ApplicationManager.getApplication();
        if (!app.isHeadlessEnvironment()) app.invokeLater(NativeCoreStartupActivity::ensureEditorDefaults);
    }

    static void ensureEditorDefaults() {
        var props = PropertiesComponent.getInstance();
        String key = "nativecore.typography.v2";
        if (props.getBoolean(key, false)) return;
        var options = com.intellij.openapi.editor.colors.impl.AppEditorFontOptions.getInstance();
        var current = options.getFontPreferences();
        var prefs = new com.intellij.openapi.editor.colors.impl.FontPreferencesImpl();
        current.copyTo(prefs);
        String family = current.getFontFamily();
        if (!props.getBoolean("nativecore.font.initialized", false)
                && current.getSize(family) == com.intellij.openapi.editor.colors.FontPreferences.DEFAULT_FONT_SIZE) {
            prefs.setSize(family, 14);
        }
        if (current.getLineSpacing() == com.intellij.openapi.editor.colors.FontPreferences.DEFAULT_LINE_SPACING) {
            prefs.setLineSpacing(1.45f);
        }
        options.update(prefs);
        var console = com.intellij.openapi.editor.colors.impl.AppConsoleFontOptions.getInstance();
        if (console.isUseEditorFont()) {
            var consolePrefs = new com.intellij.openapi.editor.colors.impl.FontPreferencesImpl();
            prefs.copyTo(consolePrefs);
            consolePrefs.setSize(family, 13);
            console.setUseEditorFont(false);
            console.update(consolePrefs);
        }
        com.intellij.openapi.editor.EditorFactory.getInstance().refreshAllEditors();
        props.setValue(key, true);
    }

    private static void ensureDefaultDarkTheme() {
        var app = ApplicationManager.getApplication();
        if (app == null || app.isHeadlessEnvironment()) return;
        PropertiesComponent props = PropertiesComponent.getInstance();
        String key = "nativecore.themePack.initialized";
        if (props.getBoolean(key, false)) return;
        app.invokeLater(() -> {
            LafManager laf = LafManager.getInstance();
            var current = laf.getCurrentUIThemeLookAndFeel();
            if (current != null && !"NativeCore Dark".equals(current.getName())
                    && (props.getBoolean("nativecore.obsidian.initialized", false) || !List.of("Dark", "Darcula", "Light", "IntelliJ Light", "New Dark", "New Light",
                    "Islands Dark", "Islands Light").contains(current.getName()))) {
                props.setValue(key, true);
                return;
            }
            for (UIThemeLookAndFeelInfo theme : kotlin.sequences.SequencesKt.asIterable(laf.getInstalledThemes())) {
                if ("NativeCore Dark".equals(theme.getName())) {
                    laf.setCurrentLookAndFeel(theme, true);
                    var colors = com.intellij.openapi.editor.colors.EditorColorsManager.getInstance();
                    var scheme = colors.getSchemeForCurrentUITheme();
                    if (scheme != null) colors.setGlobalScheme(scheme);
                    laf.updateUI();
                    props.setValue(key, true);
                    return;
                }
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
            var props = PropertiesComponent.getInstance(project);
            if (!ApplicationManager.getApplication().isHeadlessEnvironment()
                    && !props.getBoolean("nativecore.compactTree", false)
                    && ReactNativeWorkspace.of(project).isMobile()) {
                var view = com.intellij.ide.projectView.ProjectView.getInstance(project);
                String pane = com.intellij.ide.projectView.impl.ProjectViewPane.ID;
                view.setCompactDirectories(pane, true);
                view.setHideEmptyPackages(pane, true);
                props.setValue("nativecore.compactTree", true);
            }
            if (!ApplicationManager.getApplication().isHeadlessEnvironment()
                    && !props.getBoolean("nativecore.stripes.v2", false)) {
                var manager = com.intellij.openapi.wm.ToolWindowManager.getInstance(project);
                for (String id : List.of("Bookmarks", "Notifications", "Meet New UI", "Structure", "TODO", "Learn", "Endpoints")) {
                    var window = manager.getToolWindow(id);
                    if (window != null && !window.isVisible()) window.setShowStripeButton(false);
                }
                props.setValue("nativecore.stripes.v2", true);
            }
        });
    }

    static void ensureReactNativeRunConfigurations(@NotNull Project project) {
        ReactNativeWorkspace workspace = ReactNativeWorkspace.of(project);
        if (!workspace.isMobile()) return;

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

        if (workspace.isExpo()) {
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
        AnAction builtInUpdate = actions.getAction("CheckForUpdate");
        if (builtInUpdate != null && !(builtInUpdate instanceof NativeCoreActions.CheckForUpdates)) {
            actions.replaceAction("CheckForUpdate", new NativeCoreActions.CheckForUpdates());
        }
    }

    private static boolean isAdOrPromoClass(String className) {
        if (className == null) return false;
        return className.contains("PluginAdvertiser")
            || className.contains("Ultimate")
            || className.contains("TechInsightsLabPromoter")
            || className.endsWith(".LearnIdeTabFactory")
            || className.endsWith(".ProjectsTabFactory")
            || className.contains("JBAcademyInteractiveCourse")
            || className.contains("Trial");
    }
}
