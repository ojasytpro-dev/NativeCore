package dev.nativecore.ide;

import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerEnablementSupport;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import com.redhat.devtools.lsp4ij.server.OSProcessStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPCompletionFeature;
import com.redhat.devtools.lsp4ij.features.completion.CompletionPrefix;
import com.intellij.codeInsight.completion.CompletionResultSet;
import com.intellij.codeInsight.lookup.LookupElement;
import org.eclipse.lsp4j.CompletionItem;
import nativecore.Json;
import org.eclipse.lsp4j.ConfigurationParams;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Runs the official Tailwind language server only for trusted Tailwind projects. */
public final class TailwindLanguageServerFactory implements LanguageServerFactory, LanguageServerEnablementSupport {
    private static final String DISABLED_KEY = "nativecore.tailwind.disabled";
    private static final List<String> CONFIG_FILES = List.of(
        "tailwind.config.js", "tailwind.config.cjs", "tailwind.config.mjs",
        "tailwind.config.ts", "tailwind.config.cts", "tailwind.config.mts");
    private static final List<String> PACKAGES = List.of("tailwindcss", "nativewind", "@tailwindcss/postcss", "@tailwindcss/vite");
    private static final Map<String, Object> TAILWIND = Map.of(
        "suggestions", true, "hovers", true, "colorDecorators", true,
        "classAttributes", List.of("class", "className", "ngClass", "class:list"),
        "classFunctions", List.of("clsx", "classnames", "cn", "cva", "twMerge", "tv")
    );
    private static final Map<String, Object> EDITOR = Map.of("tabSize", 2);

    @Override public boolean isEnabled(Project project) {
        String base = project.getBasePath();
        return base != null && TrustedProjects.isProjectTrusted(project)
            && !PropertiesComponent.getInstance(project).getBoolean(DISABLED_KEY, false)
            && usesTailwind(Path.of(base));
    }

    @Override public void setEnabled(boolean enabled, Project project) {
        PropertiesComponent.getInstance(project).setValue(DISABLED_KEY, !enabled, false);
    }

    static boolean usesTailwind(Path root) {
        if (CONFIG_FILES.stream().anyMatch(file -> Files.isRegularFile(root.resolve(file)))) return true;
        Path manifest = root.resolve("package.json");
        try {
            if (!Files.isRegularFile(manifest) || Files.size(manifest) > 1024 * 1024) return false;
            var project = Json.object(Json.parse(Files.readString(manifest)));
            for (String scope : List.of("dependencies", "devDependencies", "peerDependencies")) {
                var dependencies = Json.object(project.get(scope));
                if (PACKAGES.stream().anyMatch(dependencies::containsKey)) return true;
            }
        } catch (IOException | IllegalArgumentException ignored) {
            // An incomplete package.json edit can temporarily make detection fail.
        }
        return false;
    }

    @Override public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
        if (!TrustedProjects.isProjectTrusted(project)) {
            throw new IllegalStateException("Trust the project before starting Tailwind CSS IntelliSense.");
        }
        String developmentServer = System.getProperty("nativecore.tailwind.server", "");
        Path server = developmentServer.isBlank()
            ? NativeCorePaths.engine().resolveSibling("tailwind/bin/tailwindcss-language-server")
            : Path.of(developmentServer);
        if (!Files.isRegularFile(server)) throw new IllegalStateException("The bundled Tailwind language server is missing.");
        String node = NativeCorePaths.languageServerNode();
        var command = new GeneralCommandLine(NativeCorePaths.engine().toString(), "--lsp",
            Long.toString(ProcessHandle.current().pid()), node, server.toAbsolutePath().toString());
        if (project.getBasePath() != null) command.withWorkDirectory(project.getBasePath());
        return new OSProcessStreamConnectionProvider(command);
    }

    @Override public @NotNull LSPClientFeatures createClientFeatures() {
        return new LSPClientFeatures().setCompletionFeature(
            new LSPCompletionFeature() {
                @Override public void addLookupItem(LSPCompletionContext context,
                        CompletionPrefix prefix,
                        CompletionResultSet result,
                        LookupElement element, int priority,
                        CompletionItem item) {
                    super.addLookupItem(context, prefix, result, element, priority + 1500, item);
                }
            });
    }

    @Override public @NotNull LanguageClientImpl createLanguageClient(@NotNull Project project) {
        return new LanguageClientImpl(project) {
            @Override public CompletableFuture<List<Object>> configuration(ConfigurationParams params) {
                return CompletableFuture.completedFuture(params.getItems().stream()
                    .map(item -> configurationSection(item.getSection()))
                    .toList());
            }
        };
    }

    private static Object configurationSection(String section) {
        if (section == null || section.isBlank()) return Map.of("tailwindCSS", TAILWIND, "editor", EDITOR);
        if (section.equals("tailwindCSS")) return TAILWIND;
        if (section.equals("editor")) return EDITOR;
        if (section.startsWith("tailwindCSS.")) return TAILWIND.get(section.substring("tailwindCSS.".length()));
        if (section.startsWith("editor.")) return EDITOR.get(section.substring("editor.".length()));
        return null;
    }
}
