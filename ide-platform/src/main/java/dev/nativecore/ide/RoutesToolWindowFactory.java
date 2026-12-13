package dev.nativecore.ide;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.ColoredTreeCellRenderer;
import com.intellij.ui.DocumentAdapter;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.treeStructure.Tree;
import nativecore.BackendBridge;
import org.jetbrains.annotations.NotNull;
import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.tree.*;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Clean native JetBrains tree view for Expo Router routes with SearchTextField and ActionToolbar.
 */
public final class RoutesToolWindowFactory implements ToolWindowFactory, DumbAware {
    @Override public boolean isApplicable(@NotNull Project project) { return ReactNativeWorkspace.of(project) == ReactNativeWorkspace.EXPO_ROUTER; }

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow window) {
        NativeCoreProjectService session = NativeCoreProjectService.get(project);
        Tree tree = new Tree(new DefaultMutableTreeNode("Expo Router"));
        tree.setRowHeight(24);
        tree.setRootVisible(false);
        tree.setShowsRootHandles(true);

        SearchTextField filterField = new SearchTextField(false);
        filterField.getTextEditor().getEmptyText().setText("Filter routes...");

        AtomicReference<List<BackendBridge.RouteNode>> latestRoutes = new AtomicReference<>(List.of());
        AtomicReference<String> appScheme = new AtomicReference<>("");

        Runnable rebuildTree = () -> {
            String query = filterField.getText() == null ? "" : filterField.getText().trim().toLowerCase(Locale.ROOT);
            DefaultMutableTreeNode root = new DefaultMutableTreeNode("Expo Router");
            addRoutes(root, latestRoutes.get(), query);
            tree.setModel(new DefaultTreeModel(root));
            for (int row = 0; row < tree.getRowCount(); row++) tree.expandRow(row);
        };

        Runnable refresh = () -> session.engine().thenAccept(bridge -> {
            bridge.projectInfo().thenAccept(info -> appScheme.set(info.scheme()));
            bridge.routes().thenAccept(routes -> session.ui(() -> {
                latestRoutes.set(routes);
                rebuildTree.run();
            })).exceptionally(error -> { session.error(error); return null; });
        }).exceptionally(error -> { session.error(error); return null; });
        session.setRefreshRoutesHook(refresh);

        filterField.addDocumentListener(new DocumentAdapter() {
            @Override protected void textChanged(@NotNull DocumentEvent e) { rebuildTree.run(); }
        });

        tree.setCellRenderer(new ColoredTreeCellRenderer() {
            @Override
            public void customizeCellRenderer(@NotNull JTree owner, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean hasFocus) {
                Object item = ((DefaultMutableTreeNode) value).getUserObject();
                if (item instanceof BackendBridge.RouteNode route) {
                    setIcon(switch (route.kind()) {
                        case "group" -> com.intellij.icons.AllIcons.Nodes.Folder;
                        case "layout" -> IconLoader.getIcon("/icons/settings.svg", RoutesToolWindowFactory.class);
                        default -> IconLoader.getIcon("/icons/route-screen.svg", RoutesToolWindowFactory.class);
                    });
                    append(route.name(), SimpleTextAttributes.REGULAR_ATTRIBUTES);
                    if (!route.path().isBlank() && !"group".equals(route.kind())) {
                        append("  " + route.path(), SimpleTextAttributes.GRAYED_SMALL_ATTRIBUTES);
                    }
                    setToolTipText(route.file());
                }
            }
        });

        Runnable launchSelectedRoute = () -> {
            if (tree.getSelectionPath() == null) return;
            Object item = ((DefaultMutableTreeNode) tree.getSelectionPath().getLastPathComponent()).getUserObject();
            if (!(item instanceof BackendBridge.RouteNode route)) return;
            String routeUrl = route.path().isBlank() ? "/" : route.path();
            session.previewRoute(routeUrl);
            String serial = session.serial();
            if (serial.isBlank()) {
                Messages.showInfoMessage(project, "Connect an Android device to launch " + routeUrl + ".", "Expo Route");
                return;
            }
            String scheme = appScheme.get().isBlank() ? "myapp" : appScheme.get();
            String normalizedPath = routeUrl.startsWith("/") ? routeUrl.substring(1) : routeUrl;
            session.run(b -> b.action("deep_link", serial, scheme + "://" + normalizedPath));
        };

        tree.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (SwingUtilities.isRightMouseButton(event)) {
                    int row = tree.getRowForLocation(event.getX(), event.getY());
                    if (row >= 0) tree.setSelectionRow(row);
                    if (tree.getSelectionPath() == null) return;
                    Object item = ((DefaultMutableTreeNode) tree.getSelectionPath().getLastPathComponent()).getUserObject();
                    if (!(item instanceof BackendBridge.RouteNode route)) return;
                    JPopupMenu menu = new JPopupMenu();
                    if (!route.file().isBlank() && !"group".equals(route.kind())) {
                        JMenuItem openItem = new JMenuItem("Open File");
                        openItem.addActionListener(e -> openRouteFile(project, route));
                        menu.add(openItem);
                    }
                    if (!route.path().isBlank()) {
                        JMenuItem launchItem = new JMenuItem("Open on Device");
                        launchItem.addActionListener(e -> launchSelectedRoute.run());
                        menu.add(launchItem);
                        JMenuItem copyItem = new JMenuItem("Copy Route Path");
                        copyItem.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard()
                            .setContents(new StringSelection(route.path()), null));
                        menu.add(copyItem);
                    }
                    menu.show(tree, event.getX(), event.getY());
                    return;
                }
                if (event.getClickCount() != 2 || tree.getSelectionPath() == null) return;
                Object item = ((DefaultMutableTreeNode) tree.getSelectionPath().getLastPathComponent()).getUserObject();
                if (item instanceof BackendBridge.RouteNode route) {
                    if (!route.path().isBlank()) session.previewRoute(route.path());
                    openRouteFile(project, route);
                }
            }
        });

        DefaultActionGroup toolbarGroup = new DefaultActionGroup();
        toolbarGroup.add(new DumbAwareAction("New Route", "Create Expo Router screen or layout",
            IconLoader.getIcon("/icons/file-tsx.svg", RoutesToolWindowFactory.class)) {
            @Override public void actionPerformed(@NotNull AnActionEvent e) {
                NewReactNativeFileAction.openWizardForProject(project, null);
            }
        });
        toolbarGroup.add(new DumbAwareAction("Open on Device", "Open selected route on connected device",
            IconLoader.getIcon("/icons/smartphone.svg", RoutesToolWindowFactory.class)) {
            @Override public void actionPerformed(@NotNull AnActionEvent e) { launchSelectedRoute.run(); }
        });
        toolbarGroup.add(new DumbAwareAction("Refresh", "Reload Expo Router tree",
            IconLoader.getIcon("/icons/refresh.svg", RoutesToolWindowFactory.class)) {
            @Override public void actionPerformed(@NotNull AnActionEvent e) { refresh.run(); }
        });
        ActionToolbar actionToolbar = ActionManager.getInstance().createActionToolbar("NativeCoreRoutesToolbar", toolbarGroup, true);
        actionToolbar.setTargetComponent(tree);

        JPanel top = new JPanel(new BorderLayout(4, 2));
        top.add(actionToolbar.getComponent(), BorderLayout.WEST);
        top.add(filterField, BorderLayout.CENTER);

        JPanel panel = new JPanel(new BorderLayout());
        panel.add(top, BorderLayout.NORTH);
        panel.add(new JBScrollPane(tree), BorderLayout.CENTER);
        window.getContentManager().addContent(ContentFactory.getInstance().createContent(panel, "", false));
        refresh.run();
    }

    private static void openRouteFile(Project project, BackendBridge.RouteNode route) {
        if (route.file().isBlank() || project.getBasePath() == null || "group".equals(route.kind())) return;
        var file = LocalFileSystem.getInstance().findFileByNioFile(Path.of(project.getBasePath()).resolve(route.file()));
        if (file != null) new OpenFileDescriptor(project, file).navigate(true);
    }

    private static boolean addRoutes(DefaultMutableTreeNode parent, List<BackendBridge.RouteNode> routes, String query) {
        boolean anyAdded = false;
        for (var route : routes) {
            DefaultMutableTreeNode node = new DefaultMutableTreeNode(route);
            boolean childMatch = addRoutes(node, route.children(), query);
            boolean selfMatch = query.isEmpty()
                || route.name().toLowerCase(Locale.ROOT).contains(query)
                || route.path().toLowerCase(Locale.ROOT).contains(query)
                || route.file().toLowerCase(Locale.ROOT).contains(query);
            if (selfMatch || childMatch) {
                parent.add(node);
                anyAdded = true;
            }
        }
        return anyAdded;
    }
}
