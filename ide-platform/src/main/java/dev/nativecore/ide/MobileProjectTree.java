package dev.nativecore.ide;

import com.intellij.ide.projectView.TreeStructureProvider;
import com.intellij.ide.projectView.ViewSettings;
import com.intellij.ide.util.treeView.AbstractTreeNode;
import com.intellij.openapi.project.DumbAware;
import com.intellij.psi.PsiDirectory;

import java.util.Collection;
import java.util.Set;

/** Presentation only. Keep dependencies available to the language servers. */
public final class MobileProjectTree implements TreeStructureProvider, DumbAware {
    private static final Set<String> HIDDEN = Set.of("node_modules", ".expo", ".claude", ".vscode", ".git");

    @Override public Collection<AbstractTreeNode<?>> modify(AbstractTreeNode<?> parent,
            Collection<AbstractTreeNode<?>> children, ViewSettings settings) {
        var project = parent.getProject();
        if (project == null || !ReactNativeWorkspace.of(project).isMobile()) return children;
        return children.stream().filter(child -> !(child.getValue() instanceof PsiDirectory dir)
            || !HIDDEN.contains(dir.getName())).toList();
    }
}
