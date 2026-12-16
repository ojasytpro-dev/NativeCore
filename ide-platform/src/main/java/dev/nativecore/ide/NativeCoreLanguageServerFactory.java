package dev.nativecore.ide;

import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import com.redhat.devtools.lsp4ij.server.OSProcessStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import org.jetbrains.annotations.NotNull;

import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPCompletionFeature;
import com.redhat.devtools.lsp4ij.features.completion.CompletionPrefix;
import com.intellij.codeInsight.completion.CompletionResultSet;
import com.intellij.codeInsight.lookup.LookupElement;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.ConfigurationParams;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.nio.file.Path;
import java.util.Map;

/** Uses LSP4IJ's native editor integration and lifecycle-managed stdio transport. */
public final class NativeCoreLanguageServerFactory implements LanguageServerFactory {
    @Override public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
        if (!TrustedProjects.isProjectTrusted(project)) {
            throw new IllegalStateException("Trust this project before starting its TypeScript language service.");
        }
        project.getService(PredictionService.class).start();
        Path engine = NativeCorePaths.engine();
        Path home = Path.of(System.getProperty("nativecore.typescript.home", engine.getParent().toString()));
        Path server = home.resolve("node_modules/@vtsls/language-server/bin/vtsls.js");
        String node = NativeCorePaths.languageServerNode();
        var command = new GeneralCommandLine(engine.toString(), "--lsp",
            Long.toString(ProcessHandle.current().pid()), node, server.toAbsolutePath().toString());
        if (project.getBasePath() != null) command.withWorkDirectory(project.getBasePath());
        return new OSProcessStreamConnectionProvider(command);
    }

    @Override public @NotNull LSPClientFeatures createClientFeatures() {
        return new LSPClientFeatures().setCompletionFeature(new LSPCompletionFeature() {
            @Override public void addLookupItem(LSPCompletionContext context, CompletionPrefix prefix,
                                                CompletionResultSet result, LookupElement element,
                                                int priority, CompletionItem item) {
                // Keep vtsls' ordering within the group and LSP4IJ's insertion/resolve handlers.
                if (item.getKind() == org.eclipse.lsp4j.CompletionItemKind.Property ||
                    item.getKind() == org.eclipse.lsp4j.CompletionItemKind.Field) {
                    ScriptContext.INSTANCE.record(context.getParameters(), item.getLabel());
                }
                int boost = switch (item.getKind() == null ? "" : item.getKind().name()) {
                    case "Property", "Field", "EnumMember", "Value" -> 200;
                    default -> 0;
                };
                super.addLookupItem(context, prefix, result, element, priority + 1000 + boost, item);
            }
        });
    }

    private static final Map<String, Object> INLAYS = Map.of(
        "parameterNames", Map.of("enabled", "all", "suppressWhenArgumentMatchesName", true),
        "variableTypes", Map.of("enabled", true, "suppressWhenTypeMatchesName", true),
        "parameterTypes", Map.of("enabled", true),
        "functionLikeReturnTypes", Map.of("enabled", true));

    private static final Map<String, Boolean> SUGGEST = Map.of(
        "enabled", true, "autoImports", true, "includeCompletionsForImportStatements", true,
        "completeFunctionCalls", true);

    // A syntax-only response during startup has no JSX props or import edits.
    // Let the semantic server answer, and leave truncation to the IDE after matching.
    private static final Map<String, Object> SETTINGS = Map.of(
        "typescript", Map.of(
            "tsserver", Map.of("useSeparateSyntaxServer", false, "useSyntaxServer", "never", "maxTsServerMemory", 4096),
            "suggest", SUGGEST, "inlayHints", INLAYS, "validate", Map.of("enable", true),
            "preferences", Map.of("preferTypeOnlyAutoImports", true, "includePackageJsonAutoImports", "on"),
            "autoClosingTags", false),
        "javascript", Map.of("autoClosingTags", false, "suggest", SUGGEST, "inlayHints", INLAYS, "validate", Map.of("enable", true),
            "preferences", Map.of("includePackageJsonAutoImports", "on")),
        "js/ts", Map.of("implicitProjectConfig", Map.of("checkJs", true)),
        "vtsls", Map.of("autoUseWorkspaceTsdk", true, "experimental", Map.of(
            "completion", Map.of("enableServerSideFuzzyMatch", true))));

    private static Object section(String name) {
        Object value = SETTINGS;
        if (name == null || name.isBlank()) return value;
        for (String key : name.split("\\.")) {
            if (!(value instanceof Map<?, ?> map)) return null;
            value = map.get(key);
        }
        return value;
    }

    @Override public @NotNull LanguageClientImpl createLanguageClient(@NotNull Project project) {
        return new LanguageClientImpl(project) {
            @Override protected Object createSettings() {
                return SETTINGS;
            }

            @Override public CompletableFuture<List<Object>> configuration(ConfigurationParams params) {
                return CompletableFuture.completedFuture(params.getItems().stream()
                    .map(item -> section(item.getSection())).toList());
            }

            @Override public void handleServerStatusChanged(ServerStatus status) {
                if (status == ServerStatus.started) triggerChangeConfiguration();
            }
        };
    }
}
