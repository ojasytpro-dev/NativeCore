package dev.nativecore.ide;

import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.treeStructure.Tree;
import nativecore.BackendBridge;
import org.jetbrains.annotations.NotNull;
import javax.swing.*;
import javax.swing.tree.*;
import java.awt.BorderLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.List;

public final class RoutesToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow window) {
        NativeCoreProjectService session = NativeCoreProjectService.get(project);
        Tree tree = new Tree(new DefaultMutableTreeNode("Expo Router"));
        tree.setRowHeight(24);
        tree.setCellRenderer(new DefaultTreeCellRenderer() {
            @Override public java.awt.Component getTreeCellRendererComponent(JTree owner, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean focus) {
                super.getTreeCellRendererComponent(owner, value, selected, expanded, leaf, row, focus);
                Object item = ((DefaultMutableTreeNode) value).getUserObject();
                if (item instanceof BackendBridge.RouteNode route) setText(route.name());
                return this;
            }
        });
        Runnable refresh = () -> session.engine().thenCompose(BackendBridge::routes).thenAccept(routes -> session.ui(() -> {
            DefaultMutableTreeNode root = new DefaultMutableTreeNode("Expo Router");
            addRoutes(root, routes);
            tree.setModel(new DefaultTreeModel(root));
            for (int row = 0; row < tree.getRowCount(); row++) tree.expandRow(row);
        })).exceptionally(error -> { session.error(error); return null; });
        tree.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() != 2 || tree.getSelectionPath() == null || project.getBasePath() == null) return;
                Object item = ((DefaultMutableTreeNode) tree.getSelectionPath().getLastPathComponent()).getUserObject();
                if (item instanceof BackendBridge.RouteNode route && !route.file().isBlank()) {
                    var file = LocalFileSystem.getInstance().findFileByNioFile(Path.of(project.getBasePath()).resolve(route.file()));
                    if (file != null) new OpenFileDescriptor(project, file).navigate(true);
                }
            }
        });
        JPanel panel = new JPanel(new BorderLayout());
        JButton reload = new JButton("Refresh routes");
        reload.addActionListener(event -> refresh.run());
        panel.add(reload, BorderLayout.NORTH);
        panel.add(new JBScrollPane(tree));
        window.getContentManager().addContent(ContentFactory.getInstance().createContent(panel, "", false));
        refresh.run();
    }
    private static void addRoutes(DefaultMutableTreeNode parent, List<BackendBridge.RouteNode> routes) {
        for (var route : routes) { var node = new DefaultMutableTreeNode(route); parent.add(node); addRoutes(node, route.children()); }
    }
}
