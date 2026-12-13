package dev.nativecore.ide;

import com.intellij.codeInsight.template.impl.TemplateSettings;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ApplicationNamesInfo;
import com.intellij.openapi.application.ApplicationStarter;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import nativecore.Json;
import org.jetbrains.annotations.NotNull;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Product bootstrap check, run in an isolated headless process by packaging verification. */
@SuppressWarnings("deprecation")
public final class NativeCoreCheckStarter implements ApplicationStarter {
    @Override public String getCommandName() { return "nativecoreCheck"; }
    @Override public boolean isHeadless() { return true; }

    @Override public void main(@NotNull List<String> args) {
        try {
            String brand = ApplicationNamesInfo.getInstance().getFullProductName();
            if (!"NativeCore".equals(brand)) throw new IllegalStateException("Unexpected product name: " + brand);
            var languageClient = PluginManagerCore.getPlugin(PluginId.getId("com.redhat.devtools.lsp4ij"));
            if (languageClient == null || !languageClient.isEnabled()) throw new IllegalStateException("LSP4IJ is unavailable");
            for (String id : List.of("com.intellij.java", "com.intellij.java.ide", "org.jetbrains.idea.maven", "org.jetbrains.plugins.gradle")) {
                if (PluginManagerCore.getPlugin(PluginId.getId(id)) != null) {
                    throw new IllegalStateException("Unexpected bundled plugin: " + id);
                }
            }
            var actions = ActionManager.getInstance();
            for (String id : List.of("NativeCore.Recovery", "NativeCore.ClearCache", "NativeCore.GradleClean",
                    "NativeCore.ReinstallDebug", "NativeCore.ConvertSvg", "NativeCore.DeepLink", "NativeCore.DevMenu", "NativeCore.Reload")) {
                if (actions.getAction(id) == null) throw new IllegalStateException("Missing action " + id);
            }
            var newProject = actions.getAction("WelcomeScreen.CreateNewProject");
            var welcome = (ActionGroup) actions.getAction("WelcomeScreen.DefaultNewProjectActionGroup");
            if (!(newProject instanceof NewReactNativeProjectAction)
                    || !List.of(welcome.getChildren(null)).contains(newProject)) {
                throw new IllegalStateException("Welcome screen does not open the NativeCore project wizard");
            }
            if (actions.getAction("NativeCore.ShowDeviceManager") == null
                    || actions.getAction("NativeCore.ShowDevices") == null
                    || actions.getAction("NativeCore.ShowReactNative") == null
                    || actions.getAction("NativeCore.NewReactNativeFile") == null
                    || actions.getAction("NativeCore.GoToExpoRoute") == null
                    || actions.getAction("NativeCore.DeviceTargetCombo") == null
                    || actions.getAction("NativeCore.RunMenuEntries") == null
                    || actions.getAction("NativeCore.ToolsMenuEntries") == null
                    || actions.getAction("NativeCore.OpenDevTools") == null) {
                throw new IllegalStateException("Missing NativeCore tool window, menu, or React Native actions");
            }
            var textmate = PluginManagerCore.getPlugin(PluginId.getId("org.jetbrains.plugins.textmate"));
            if (textmate == null || !textmate.isEnabled()) throw new IllegalStateException("TextMate plugin is unavailable");
            var fileTypes = FileTypeManager.getInstance();
            for (String sample : List.of("App.tsx", "index.ts", "App.jsx", "index.js")) {
                if (fileTypes.getFileTypeByFileName(sample) == PlainTextFileType.INSTANCE) {
                    throw new IllegalStateException("Expected syntax-highlighted file type for " + sample);
                }
            }
            var templates = TemplateSettings.getInstance();
            for (String key : List.of("rafce", "ranfs", "rnfs", "rnrefresh", "expolayout", "nwbutton", "rnfe", "rnfes", "useState", "useEffect", "StyleSheet.create", "rnfl", "rnreanim", "nwcard", "exporoute")) {
                if (templates.getTemplate(key, "NativeCore React Native") == null) {
                    throw new IllegalStateException("Missing React Native live template: " + key);
                }
            }
            NativeCoreStartupActivity.stripGlobalPromotions();
            String[] implementation = new String[1];
            ApplicationManager.getApplication().invokeAndWait(() -> {
                var factory = EditorFactory.getInstance();
                var document = factory.createDocument("const greeting = 'NativeCore';\n");
                var editor = factory.createEditor(document);
                try {
                    implementation[0] = editor.getClass().getName();
                    if (!implementation[0].equals("com.intellij.openapi.editor.impl.EditorImpl")) throw new IllegalStateException("Unexpected editor implementation");
                    editor.getCaretModel().moveToOffset(6);
                    if (editor.getCaretModel().getOffset() != 6) throw new IllegalStateException("Native caret model failed");
                } finally { factory.releaseEditor(editor); }
            });
            String result = Json.stringify(Map.of("product", brand, "editor", implementation[0], "lspClient", languageClient.getPluginId().getIdString(), "status", "passed"));
            if (args.size() > 1) Files.writeString(Path.of(args.get(1)), result);
            System.out.println(result);
            System.exit(0);
        } catch (Throwable error) {
            error.printStackTrace();
            System.exit(1);
        }
    }
}
