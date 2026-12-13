package dev.nativecore.ide;

import com.intellij.openapi.fileEditor.impl.EditorTabTitleProvider;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

public final class CompactTabTitle implements EditorTabTitleProvider {
    @Override public String getEditorTabTitle(@NotNull Project project, @NotNull VirtualFile file) {
        String name = file.getName();
        return file.isInLocalFileSystem() && name.length() > 22
            ? StringUtil.shortenTextWithEllipsis(name, 22, 8) : null;
    }
}
