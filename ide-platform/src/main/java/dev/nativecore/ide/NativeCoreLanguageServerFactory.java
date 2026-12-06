package dev.nativecore.ide;

import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.server.OSProcessStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import org.jetbrains.annotations.NotNull;

/** Uses LSP4IJ's native editor integration and lifecycle-managed stdio transport. */
public final class NativeCoreLanguageServerFactory implements LanguageServerFactory {
    @Override public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
        if (!TrustedProjects.isProjectTrusted(project)) {
            throw new IllegalStateException("Trust this project before starting its TypeScript language service.");
        }
        GeneralCommandLine command = new GeneralCommandLine(NativeCorePaths.engine().toString(),
            "--lsp", Long.toString(ProcessHandle.current().pid()));
        if (project.getBasePath() != null) command.withWorkDirectory(project.getBasePath());
        OSProcessStreamConnectionProvider provider = new OSProcessStreamConnectionProvider();
        provider.setCommandLine(command);
        return provider;
    }
}
