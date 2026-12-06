package dev.nativecore.ide;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ApplicationNamesInfo;
import com.intellij.openapi.application.ApplicationStarter;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.extensions.PluginId;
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
