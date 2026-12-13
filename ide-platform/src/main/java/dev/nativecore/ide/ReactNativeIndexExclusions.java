package dev.nativecore.ide;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.impl.DirectoryIndexExcludePolicy;
import com.intellij.openapi.vfs.VfsUtilCore;

import java.util.List;

/** Only affects IntelliJ indexes. The external language server resolves packages on disk. */
public final class ReactNativeIndexExclusions implements DirectoryIndexExcludePolicy {
    private static final List<String> OUTPUTS = List.of(
        "android/build", "android/app/build", "android/.gradle", "ios/build",
        ".expo", ".next", "dist", "node_modules"
    );
    private final Project project;

    public ReactNativeIndexExclusions(Project project) {
        this.project = project;
    }

    @Override public String[] getExcludeUrlsForProject() {
        String base = project.getBasePath();
        if (base == null || !ReactNativeWorkspace.of(project).isMobile()) return new String[0];
        // URLs also cover folders generated after the workspace is opened.
        return OUTPUTS.stream().map(path -> VfsUtilCore.pathToUrl(base + "/" + path)).toArray(String[]::new);
    }
}
