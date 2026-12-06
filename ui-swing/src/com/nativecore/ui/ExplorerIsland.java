package com.nativecore.ui;

import nativecore.BackendBridge;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.tree.*;
import java.awt.*;
import java.awt.event.*;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Left Island (#1B1C20): Project Explorer, Outline, Git, and NPM Scripts views. */
public final class ExplorerIsland extends IslandCard {
    private static final Set<String> SKIP = Set.of("node_modules", ".git", ".expo", "build", "dist");

    private final CardLayout views = new CardLayout();
    private final JPanel viewHost = new JPanel(views);
    private final JLabel headerTitle = new JLabel("Project");
    private final JPanel headerActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));

    private final ExplorerTree tree = new ExplorerTree(new DefaultMutableTreeNode("Open a workspace"));
    private final JPanel filterBar = new JPanel(new BorderLayout(6, 0));
    private final JTextField filterField = new JTextField();

    private final JPanel outlineHost = new JPanel(new BorderLayout());
    private final JPanel gitHost = new JPanel(new BorderLayout());
    private final JPanel scriptsHost = new JPanel(new BorderLayout());
    private final JPanel drawerContainer = new JPanel(new BorderLayout());
    private final JPanel drawerList = new JPanel();
    private boolean drawerExpanded;

    private final Consumer<String> openFile;
    private final SupplierWithNull<String> currentFileSupplier;
    private final Consumer<String> runScriptInTerminal;
    private BiConsumer<String, String> onRenamed = (o, n) -> { };
    private Consumer<String> onDeleted = p -> { };
    private Consumer<String> onLaunchRoute = route -> { };
    private final RnCodeIntel routeIntel = new RnCodeIntel();
    private Path workspace;
    private String gitBranch = "master";
    private String pendingLocatePath;
    private long generation;
    private int hoveredRow = -1;

    @FunctionalInterface
    public interface SupplierWithNull<T> {
        T get();
    }

    public ExplorerIsland(
        Consumer<String> openFile,
        SupplierWithNull<String> currentFileSupplier,
        Consumer<String> runScriptInTerminal
    ) {
        super(new BorderLayout());
        this.openFile = openFile;
        this.currentFileSupplier = currentFileSupplier;
        this.runScriptInTerminal = runScriptInTerminal;
        setMinimumSize(new Dimension(200, 140));

        // 32px Header with flat 1px #2B2D30 divider
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.setPreferredSize(new Dimension(1, 32));
        header.setBorder(new EmptyBorder(0, 10, 0, 6));
        headerTitle.setFont(NativeCoreTheme.UI_SEMIBOLD);
        headerTitle.setForeground(NativeCoreTheme.TEXT);
        header.add(headerTitle, BorderLayout.WEST);

        headerActions.setOpaque(false);
        headerActions.add(NativeCoreTheme.iconButton("icons/file-generic.svg", 14, "New File", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, () -> createNewItem(false)));
        headerActions.add(NativeCoreTheme.iconButton("icons/folder.svg", 14, "New Folder", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, () -> createNewItem(true)));
        headerActions.add(createCollapseAllButton());
        headerActions.add(createLocateButton());
        header.add(headerActions, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        // Explorer card (filter bar + tree)
        JPanel explorerPanel = new JPanel(new BorderLayout());
        explorerPanel.setOpaque(false);

        filterBar.setOpaque(false);
        filterBar.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, NativeCoreTheme.HAIRLINE),
            new EmptyBorder(4, 10, 4, 8)
        ));
        filterField.setFont(NativeCoreTheme.UI.deriveFont(12f));
        filterField.setBackground(NativeCoreTheme.ELEVATED);
        filterField.setForeground(NativeCoreTheme.TEXT);
        filterField.setCaretColor(NativeCoreTheme.ACCENT);
        filterField.setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
        filterField.setBorder(new EmptyBorder(4, 8, 4, 8));
        filterField.putClientProperty("JTextField.placeholderText", "Filter files…");
        filterField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { jumpToMatch(); }
            public void removeUpdate(DocumentEvent e) { jumpToMatch(); }
            public void changedUpdate(DocumentEvent e) { jumpToMatch(); }
        });
        filterField.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE) hideFilter();
                else if (e.getKeyCode() == KeyEvent.VK_ENTER) {
                    Path sel = selectedPath();
                    if (sel != null && Files.isRegularFile(sel)) openFile.accept(relativize(sel));
                    hideFilter();
                }
            }
        });
        filterBar.add(new JLabel(NativeCoreTheme.svg("icons/search.svg", 13, NativeCoreTheme.MUTED)), BorderLayout.WEST);
        filterBar.add(filterField, BorderLayout.CENTER);
        filterBar.add(NativeCoreTheme.iconButton("icons/close.svg", 12, "Close", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, this::hideFilter), BorderLayout.EAST);
        filterBar.setVisible(false);
        explorerPanel.add(filterBar, BorderLayout.NORTH);

        tree.setRootVisible(true);
        tree.setShowsRootHandles(true);
        tree.setRowHeight(24);
        tree.setOpaque(false);
        tree.setBackground(NativeCoreTheme.ISLAND);
        tree.setForeground(NativeCoreTheme.TEXT);
        tree.setFont(NativeCoreTheme.UI.deriveFont(13f));
        tree.setBorder(new EmptyBorder(4, 4, 4, 4));
        tree.putClientProperty("JTree.lineStyle", "None");
        tree.clearSelection();
        tree.setCellRenderer(new DefaultTreeCellRenderer() {
            @Override
            public Component getTreeCellRendererComponent(JTree owner, Object value, boolean selected, boolean expanded, boolean leaf, int row, boolean focus) {
                JLabel lbl = (JLabel) super.getTreeCellRendererComponent(owner, value, selected, expanded, leaf, row, false);
                lbl.setFont(NativeCoreTheme.UI);
                lbl.setIconTextGap(6);
                lbl.setBorder(new EmptyBorder(1, 4, 1, 6));
                lbl.setOpaque(false);
                setBackgroundSelectionColor(new Color(0, 0, 0, 0));
                setBackgroundNonSelectionColor(new Color(0, 0, 0, 0));
                Object item = ((DefaultMutableTreeNode) value).getUserObject();
                if (item instanceof Path p) {
                    String name = p.getFileName() == null ? p.toString() : p.getFileName().toString();
                    boolean isDir = Files.isDirectory(p);
                    lbl.setText(name);
                    lbl.setIcon(NativeCoreTheme.fileIcon(name, isDir, expanded));
                    boolean isActiveFile = !isDir && pendingLocatePath != null && relativize(p).equalsIgnoreCase(pendingLocatePath.replace('\\', '/'));
                    if (isActiveFile || selected) {
                        lbl.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(12.8f));
                        lbl.setForeground(Color.WHITE);
                    } else if (isDir) {
                        lbl.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(12.6f));
                        lbl.setForeground(Color.decode("#D1D5DB"));
                    } else {
                        lbl.setFont(NativeCoreTheme.UI);
                        lbl.setForeground(NativeCoreTheme.ICON_DEFAULT);
                    }
                } else {
                    lbl.setIcon(NativeCoreTheme.svg("icons/folder.svg", 16, NativeCoreTheme.ICON_DEFAULT));
                    lbl.setForeground(NativeCoreTheme.MUTED);
                }
                return lbl;
            }
        });

        MouseAdapter treeMouse = new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                int row = tree.getRowForLocation(e.getX(), e.getY());
                if (row != hoveredRow) {
                    hoveredRow = row;
                    tree.setCursor(Cursor.getPredefinedCursor(row >= 0 ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                    tree.repaint();
                }
            }
            @Override public void mouseExited(MouseEvent e) { hoveredRow = -1; tree.setCursor(Cursor.getDefaultCursor()); tree.repaint(); }
            @Override public void mousePressed(MouseEvent e) { maybePopup(e); }
            @Override public void mouseReleased(MouseEvent e) { maybePopup(e); }
            @Override public void mouseClicked(MouseEvent e) {
                if (workspace == null || !SwingUtilities.isLeftMouseButton(e)) return;
                TreePath sel = tree.getPathForLocation(e.getX(), e.getY());
                if (sel == null) return;
                tree.setSelectionPath(sel);
                Object item = ((DefaultMutableTreeNode) sel.getLastPathComponent()).getUserObject();
                if (item instanceof Path p && Files.isRegularFile(p)) {
                    openFile.accept(relativize(p));
                }
            }
            private void maybePopup(MouseEvent e) {
                if (!e.isPopupTrigger() || workspace == null) return;
                TreePath hit = tree.getPathForLocation(e.getX(), e.getY());
                if (hit != null) tree.setSelectionPath(hit);
                Path target = selectedPath() != null ? selectedPath() : workspace;
                buildContextMenu(target).show(tree, e.getX(), e.getY());
            }
        };
        tree.addMouseListener(treeMouse);
        tree.addMouseMotionListener(treeMouse);
        tree.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (workspace == null) return;
                if (e.getKeyCode() == KeyEvent.VK_F && e.isControlDown()) { showFilter(); e.consume(); }
                else if (e.getKeyCode() == KeyEvent.VK_ENTER) {
                    Path p = selectedPath();
                    if (p != null && Files.isRegularFile(p)) { openFile.accept(relativize(p)); e.consume(); }
                }
            }
        });

        JScrollPane treeScroll = new JScrollPane(tree);
        NativeCoreTheme.styleScrollPane(treeScroll);
        explorerPanel.add(treeScroll, BorderLayout.CENTER);
        explorerPanel.add(buildScriptsDrawer(), BorderLayout.SOUTH);

        outlineHost.setBackground(NativeCoreTheme.ISLAND);
        gitHost.setBackground(NativeCoreTheme.ISLAND);
        scriptsHost.setBackground(NativeCoreTheme.ISLAND);

        viewHost.setOpaque(false);
        viewHost.add(explorerPanel, "Explorer");
        viewHost.add(outlineHost, "Outline");
        viewHost.add(gitHost, "Git");
        viewHost.add(scriptsHost, "Scripts");
        add(viewHost, BorderLayout.CENTER);
    }

    public void setFileListeners(BiConsumer<String, String> onRenamed, Consumer<String> onDeleted, Consumer<String> onLaunchRoute) {
        this.onRenamed = onRenamed;
        this.onDeleted = onDeleted;
        this.onLaunchRoute = onLaunchRoute;
    }

    public void showView(String name) {
        headerTitle.setText("Explorer".equals(name) ? "Project" : ("Outline".equals(name) ? "Expo Routes" : name));
        headerActions.setVisible("Explorer".equals(name));
        views.show(viewHost, name);
        if ("Outline".equals(name)) refreshLocalRoutes();
        if ("Git".equals(name)) refreshGit();
        if ("Scripts".equals(name)) refreshScripts();
    }

    public void setWorkspace(Path root, String branch) {
        this.workspace = root;
        this.gitBranch = branch == null || branch.isBlank() ? "master" : branch;
        this.routeIntel.setWorkspace(root);
        long req = ++generation;
        new SwingWorker<DefaultMutableTreeNode, Void>() {
            @Override protected DefaultMutableTreeNode doInBackground() {
                DefaultMutableTreeNode node = new DefaultMutableTreeNode(root);
                populate(node, root, 0);
                return node;
            }
            @Override protected void done() {
                if (req != generation) return;
                try {
                    tree.setModel(new DefaultTreeModel(get()));
                    tree.expandRow(0);
                    tree.clearSelection();
                    if (drawerContainer != null) drawerContainer.setVisible(true);
                    if (pendingLocatePath != null) {
                        locateFile(pendingLocatePath);
                    }
                } catch (Exception ex) {
                    tree.setModel(new DefaultTreeModel(new DefaultMutableTreeNode("Could not read project")));
                }
            }
        }.execute();
        refreshGit();
        refreshScripts();
    }

    public void setRoutes(List<BackendBridge.RouteNode> nodes) {
        refreshLocalRoutes();
    }

    private void refreshLocalRoutes() {
        List<RnCodeIntel.RouteEntry> routes = routeIntel.scanExpoRoutes();
        JPanel list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setBackground(NativeCoreTheme.ISLAND);
        list.setBorder(new EmptyBorder(8, 10, 10, 10));

        if (routes.isEmpty()) {
            JLabel empty = new JLabel("No app/ or src/app/ Expo Router files detected");
            empty.setFont(NativeCoreTheme.UI.deriveFont(12f));
            empty.setForeground(NativeCoreTheme.META_GRAY);
            list.add(empty);
        } else {
            for (RnCodeIntel.RouteEntry r : routes) {
                JPanel row = new JPanel(new BorderLayout(8, 0)) {
                    @Override protected void paintComponent(Graphics graphics) {
                        Graphics2D g = (Graphics2D) graphics.create();
                        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        g.setColor(NativeCoreTheme.ELEVATED);
                        g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                        g.dispose();
                    }
                };
                row.setOpaque(false);
                row.setBorder(new EmptyBorder(6, 9, 6, 8));
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
                row.setAlignmentX(Component.LEFT_ALIGNMENT);
                row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

                JPanel leftInfo = new JPanel();
                leftInfo.setLayout(new BoxLayout(leftInfo, BoxLayout.Y_AXIS));
                leftInfo.setOpaque(false);
                JLabel pathLbl = new JLabel(r.routePath(), NativeCoreTheme.svg("icons/route-screen.svg", 13,
                    "LAYOUT".equals(r.kind()) ? NativeCoreTheme.AMBER : ("DYNAMIC".equals(r.kind()) ? NativeCoreTheme.SYN_CONSTANT : NativeCoreTheme.CYAN)), SwingConstants.LEFT);
                pathLbl.setFont(NativeCoreTheme.MONO.deriveFont(Font.BOLD, 12.5f));
                pathLbl.setForeground(NativeCoreTheme.TEXT);

                JLabel sub = new JLabel(r.kind() + "  \u00B7  " + r.relPath());
                sub.setFont(NativeCoreTheme.UI.deriveFont(11f));
                sub.setForeground(NativeCoreTheme.META_GRAY);
                leftInfo.add(pathLbl);
                leftInfo.add(sub);
                row.add(leftInfo, BorderLayout.CENTER);

                JButton openLink = NativeCoreTheme.iconButton(
                    "icons/play.svg", 12, "Launch Deep Link exp://.../" + r.routePath(),
                    new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, () -> onLaunchRoute.accept(r.routePath())
                );
                openLink.setPreferredSize(new Dimension(24, 24));
                row.add(openLink, BorderLayout.EAST);

                row.addMouseListener(new MouseAdapter() {
                    @Override public void mouseClicked(MouseEvent e) {
                        if (SwingUtilities.isLeftMouseButton(e)) openFile.accept(r.relPath());
                    }
                });
                list.add(row);
                list.add(Box.createVerticalStrut(5));
            }
        }
        outlineHost.removeAll();
        JScrollPane scroll = new JScrollPane(list);
        NativeCoreTheme.styleScrollPane(scroll);
        outlineHost.add(scroll, BorderLayout.CENTER);
        outlineHost.revalidate();
        outlineHost.repaint();
    }

    private record RouteItem(String title, String file) {
        @Override public String toString() { return title; }
    }

    private static void addRouteNode(DefaultMutableTreeNode parent, BackendBridge.RouteNode data) {
        DefaultMutableTreeNode node = new DefaultMutableTreeNode(new RouteItem(data.name() + "   " + data.path(), data.file()));
        parent.add(node);
        for (BackendBridge.RouteNode child : data.children()) addRouteNode(node, child);
    }

    public void locateFile(String relativePath) {
        this.pendingLocatePath = relativePath;
        if (workspace == null || relativePath == null || relativePath.isBlank()) return;
        Path target = workspace.resolve(relativePath).normalize();
        if (!(tree.getModel().getRoot() instanceof DefaultMutableTreeNode rootNode)) return;
        if (!(rootNode.getUserObject() instanceof Path)) return;
        TreePath path = findNodePath(rootNode, target);
        if (path != null) {
            tree.expandPath(path.getParentPath());
            tree.setSelectionPath(path);
            tree.scrollPathToVisible(path);
        }
    }

    public void collapseAll() {
        for (int i = tree.getRowCount() - 1; i >= 1; i--) tree.collapseRow(i);
    }

    private void showFilter() {
        filterBar.setVisible(true);
        revalidate();
        SwingUtilities.invokeLater(filterField::requestFocusInWindow);
    }

    private void hideFilter() {
        filterField.setText("");
        filterBar.setVisible(false);
        revalidate();
        tree.requestFocusInWindow();
    }

    private void jumpToMatch() {
        String q = filterField.getText().trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty() || !(tree.getModel().getRoot() instanceof DefaultMutableTreeNode root)) return;
        TreePath match = findMatch(root, q);
        if (match != null) {
            tree.setSelectionPath(match);
            tree.scrollPathToVisible(match);
        }
    }

    private static TreePath findMatch(DefaultMutableTreeNode node, String q) {
        if (node.getUserObject() instanceof Path p && p.getFileName() != null && p.getFileName().toString().toLowerCase(Locale.ROOT).contains(q)) {
            return new TreePath(node.getPath());
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            TreePath found = findMatch((DefaultMutableTreeNode) node.getChildAt(i), q);
            if (found != null) return found;
        }
        return null;
    }

    private static TreePath findNodePath(DefaultMutableTreeNode node, Path target) {
        if (node.getUserObject() instanceof Path p) {
            if (p.toAbsolutePath().normalize().toString().equalsIgnoreCase(target.toAbsolutePath().normalize().toString())) {
                return new TreePath(node.getPath());
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            TreePath found = findNodePath((DefaultMutableTreeNode) node.getChildAt(i), target);
            if (found != null) return found;
        }
        return null;
    }

    private Path selectedPath() {
        TreePath sel = tree.getSelectionPath();
        if (sel == null) return null;
        Object obj = ((DefaultMutableTreeNode) sel.getLastPathComponent()).getUserObject();
        return obj instanceof Path p ? p : null;
    }

    private String relativize(Path path) {
        return workspace.relativize(path).toString().replace('\\', '/');
    }

    private void createNewItem(boolean folder) {
        if (workspace == null) return;
        Path sel = selectedPath();
        Path parentDir = sel == null ? workspace : (Files.isDirectory(sel) ? sel : sel.getParent());
        String name = Overlays.prompt(this, folder ? "New Folder" : "New File", "Create inside " + parentDir.getFileName(), "");
        if (name == null || name.isBlank()) return;
        Path created = parentDir.resolve(name.trim());
        try {
            if (folder) {
                Files.createDirectories(created);
            } else {
                Files.createDirectories(created.getParent());
                Files.createFile(created);
                openFile.accept(relativize(created));
            }
            setWorkspace(workspace, gitBranch);
        } catch (IOException ex) {
            if (SwingUtilities.getWindowAncestor(this) instanceof JFrame f) Overlays.toast(f, ex.getMessage(), true);
        }
    }

    private JPopupMenu buildContextMenu(Path target) {
        Path parentDir = Files.isDirectory(target) ? target : target.getParent();
        boolean isRoot = target.normalize().equals(workspace.normalize());
        JPopupMenu menu = new JPopupMenu();

        JMenuItem newFile = new JMenuItem("New File…", NativeCoreTheme.svg("icons/file-generic.svg", 14, NativeCoreTheme.ICON_DEFAULT));
        newFile.addActionListener(e -> {
            String name = Overlays.prompt(this, "New File", "Create file inside " + parentDir.getFileName(), "");
            if (name == null || name.isBlank()) return;
            Path created = parentDir.resolve(name.trim());
            try {
                Files.createDirectories(created.getParent());
                Files.createFile(created);
                setWorkspace(workspace, gitBranch);
                openFile.accept(relativize(created));
            } catch (IOException ex) {
                if (SwingUtilities.getWindowAncestor(this) instanceof JFrame f) Overlays.toast(f, ex.getMessage(), true);
            }
        });

        JMenuItem newFolder = new JMenuItem("New Folder…", NativeCoreTheme.svg("icons/folder.svg", 14, NativeCoreTheme.ICON_DEFAULT));
        newFolder.addActionListener(e -> {
            String name = Overlays.prompt(this, "New Folder", "Create folder inside " + parentDir.getFileName(), "");
            if (name == null || name.isBlank()) return;
            try {
                Files.createDirectories(parentDir.resolve(name.trim()));
                setWorkspace(workspace, gitBranch);
            } catch (IOException ex) {
                if (SwingUtilities.getWindowAncestor(this) instanceof JFrame f) Overlays.toast(f, ex.getMessage(), true);
            }
        });

        JMenuItem rename = new JMenuItem("Rename…");
        rename.setEnabled(!isRoot);
        rename.addActionListener(e -> {
            String next = Overlays.prompt(this, "Rename", "Enter new name", target.getFileName().toString());
            if (next == null || next.isBlank() || next.trim().equals(target.getFileName().toString())) return;
            Path dest = target.resolveSibling(next.trim());
            try {
                String oldRel = relativize(target);
                Files.move(target, dest);
                onRenamed.accept(oldRel, relativize(dest));
                setWorkspace(workspace, gitBranch);
            } catch (IOException ex) {
                if (SwingUtilities.getWindowAncestor(this) instanceof JFrame f) Overlays.toast(f, ex.getMessage(), true);
            }
        });

        JMenuItem delete = new JMenuItem("Delete", NativeCoreTheme.svg("icons/trash.svg", 14, NativeCoreTheme.ROSE));
        delete.setEnabled(!isRoot);
        delete.addActionListener(e -> {
            if (!Overlays.confirm(this, "Delete Item", "Permanently delete \"" + target.getFileName() + "\"?", "Delete", true)) return;
            try {
                String rel = relativize(target);
                deleteRecursive(target);
                onDeleted.accept(rel);
                setWorkspace(workspace, gitBranch);
            } catch (IOException ex) {
                if (SwingUtilities.getWindowAncestor(this) instanceof JFrame f) Overlays.toast(f, ex.getMessage(), true);
            }
        });

        JMenuItem reveal = new JMenuItem("Reveal in File Manager", NativeCoreTheme.svg("icons/folder-open.svg", 14, NativeCoreTheme.ICON_DEFAULT));
        reveal.addActionListener(e -> revealInExplorer(target));

        menu.add(newFile);
        menu.add(newFolder);
        menu.addSeparator();
        menu.add(rename);
        menu.add(delete);
        menu.addSeparator();
        menu.add(reveal);
        return menu;
    }

    private void refreshGit() {
        gitHost.removeAll();
        JPanel container = new JPanel();
        container.setLayout(new BoxLayout(container, BoxLayout.Y_AXIS));
        container.setBackground(NativeCoreTheme.ISLAND);
        container.setBorder(new EmptyBorder(10, 12, 12, 12));

        JPanel topRow = new JPanel(new BorderLayout());
        topRow.setOpaque(false);
        topRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        topRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel branchRow = new JLabel(gitBranch, NativeCoreTheme.svg("icons/git-branch.svg", 14, NativeCoreTheme.ICON_DEFAULT), SwingConstants.LEFT);
        branchRow.setFont(NativeCoreTheme.UI_SEMIBOLD);
        branchRow.setForeground(NativeCoreTheme.TEXT);
        branchRow.setIconTextGap(7);
        topRow.add(branchRow, BorderLayout.WEST);
        topRow.add(NativeCoreTheme.iconButton("icons/refresh.svg", 14, "Refresh Git Status", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, this::refreshGit), BorderLayout.EAST);
        container.add(topRow);
        container.add(Box.createVerticalStrut(10));

        if (workspace == null) {
            JLabel empty = new JLabel("Open a workspace to inspect Git.");
            empty.setFont(NativeCoreTheme.UI.deriveFont(12f));
            empty.setForeground(NativeCoreTheme.DIM);
            empty.setAlignmentX(Component.LEFT_ALIGNMENT);
            container.add(empty);
            gitHost.add(container, BorderLayout.NORTH);
            gitHost.revalidate();
            gitHost.repaint();
            return;
        }

        Path ws = workspace;
        JScrollPane scroll = new JScrollPane(container);
        NativeCoreTheme.styleScrollPane(scroll);
        gitHost.add(scroll, BorderLayout.CENTER);
        new SwingWorker<List<List<String>>, Void>() {
            @Override protected List<List<String>> doInBackground() {
                return List.of(runGit(ws, "status", "--short"), runGit(ws, "log", "-n", "10", "--oneline"));
            }
            @Override protected void done() {
                try {
                    List<List<String>> data = get();
                    addGitSection(container, "CHANGES", data.get(0), true);
                    container.add(Box.createVerticalStrut(12));
                    addGitSection(container, "COMMITS", data.get(1), false);
                    container.revalidate();
                    container.repaint();
                } catch (Exception ignored) { }
            }
        }.execute();
    }

    private void addGitSection(JPanel parent, String title, List<String> lines, boolean isStatus) {
        JLabel hdr = new JLabel(title + " (" + lines.size() + ")");
        hdr.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(10.5f));
        hdr.setForeground(NativeCoreTheme.DIM);
        hdr.setAlignmentX(Component.LEFT_ALIGNMENT);
        parent.add(hdr);
        parent.add(Box.createVerticalStrut(6));
        if (lines.isEmpty()) {
            JLabel none = new JLabel(isStatus ? "Working tree clean" : "No commits found");
            none.setFont(NativeCoreTheme.UI.deriveFont(12f));
            none.setForeground(NativeCoreTheme.MUTED);
            none.setAlignmentX(Component.LEFT_ALIGNMENT);
            parent.add(none);
            return;
        }
        for (String line : lines) {
            if (isStatus && line.length() >= 4) {
                String badge = line.substring(0, 2).trim();
                String file = line.substring(3).trim();
                Color c = badge.contains("?") ? NativeCoreTheme.EMERALD : (badge.contains("D") ? NativeCoreTheme.ROSE : NativeCoreTheme.SELECTION_FG);
                JButton row = NativeCoreTheme.pillButton(
                    (badge.isEmpty() ? "M" : badge) + "  " + file,
                    NativeCoreTheme.fileIcon(Path.of(file).getFileName().toString(), false, false),
                    NativeCoreTheme.ISLAND,
                    NativeCoreTheme.ELEVATED,
                    c,
                    NativeCoreTheme.UI.deriveFont(12f),
                    () -> { if (Files.isRegularFile(workspace.resolve(file))) openFile.accept(file); }
                );
                row.setHorizontalAlignment(SwingConstants.LEFT);
                row.setAlignmentX(Component.LEFT_ALIGNMENT);
                row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 26));
                parent.add(row);
            } else {
                JLabel commit = new JLabel(line);
                commit.setFont(NativeCoreTheme.MONO.deriveFont(11.5f));
                commit.setForeground(NativeCoreTheme.TEXT);
                commit.setBorder(new EmptyBorder(3, 2, 3, 2));
                commit.setAlignmentX(Component.LEFT_ALIGNMENT);
                parent.add(commit);
            }
        }
    }

    private JPanel buildScriptsDrawer() {
        drawerContainer.setOpaque(false);
        drawerContainer.setBorder(new EmptyBorder(4, 8, 8, 8));
        drawerContainer.setVisible(false);

        JPanel drawerHeader = new JPanel(new BorderLayout());
        drawerHeader.setOpaque(false);
        drawerHeader.setBorder(new EmptyBorder(4, 4, 4, 4));
        drawerHeader.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        JLabel title = new JLabel("Package Scripts", NativeCoreTheme.svg("icons/package.svg", 13, NativeCoreTheme.DIM), SwingConstants.LEFT);
        title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(11.5f));
        title.setForeground(NativeCoreTheme.MUTED);
        title.setIconTextGap(6);

        JLabel chev = new JLabel(NativeCoreTheme.svg("icons/chevron-right.svg", 11, NativeCoreTheme.DIM));
        drawerHeader.add(title, BorderLayout.WEST);
        drawerHeader.add(chev, BorderLayout.EAST);

        drawerList.setLayout(new BoxLayout(drawerList, BoxLayout.Y_AXIS));
        drawerList.setOpaque(false);

        JScrollPane drawerScroll = new JScrollPane(drawerList);
        NativeCoreTheme.styleScrollPane(drawerScroll);
        drawerScroll.setPreferredSize(new Dimension(1, 132));
        drawerScroll.setVisible(drawerExpanded);

        drawerHeader.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                drawerExpanded = !drawerExpanded;
                drawerScroll.setVisible(drawerExpanded);
                chev.setIcon(NativeCoreTheme.svg(drawerExpanded ? "icons/chevron-down.svg" : "icons/chevron-right.svg", 11, NativeCoreTheme.DIM));
                drawerContainer.revalidate();
            }
        });

        drawerContainer.add(drawerHeader, BorderLayout.NORTH);
        drawerContainer.add(drawerScroll, BorderLayout.CENTER);
        return drawerContainer;
    }

    private void refreshScripts() {
        scriptsHost.removeAll();
        drawerList.removeAll();
        JPanel list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setBackground(NativeCoreTheme.ISLAND);
        list.setBorder(new EmptyBorder(8, 8, 8, 8));
        boolean found = false;
        if (workspace != null) {
            Path pkg = workspace.resolve("package.json");
            if (Files.isRegularFile(pkg)) {
                try {
                    Map<String, Object> parsed = nativecore.Json.object(nativecore.Json.parse(Files.readString(pkg)));
                    Map<String, Object> scripts = nativecore.Json.object(parsed.get("scripts"));
                    for (Map.Entry<String, Object> entry : scripts.entrySet()) {
                        found = true;
                        String name = entry.getKey();
                        String cmd = nativecore.Json.string(entry.getValue());
                        JButton row = makeScriptRow(name, cmd);
                        list.add(row);
                        list.add(Box.createVerticalStrut(2));

                        JButton miniRow = makeScriptRow(name, cmd);
                        miniRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
                        miniRow.setPreferredSize(new Dimension(180, 24));
                        drawerList.add(miniRow);
                        drawerList.add(Box.createVerticalStrut(2));
                    }
                } catch (Exception ignored) { }
            }
        }
        drawerContainer.setVisible(found);
        drawerList.revalidate();
        drawerList.repaint();
        if (workspace != null) {
            JButton expoInstall = NativeCoreTheme.pillButton(
                "expo install package...",
                NativeCoreTheme.svg("icons/package.svg", 13, NativeCoreTheme.CYAN),
                NativeCoreTheme.ELEVATED, NativeCoreTheme.ELEVATED_HOVER,
                NativeCoreTheme.TEXT, NativeCoreTheme.UI_SEMIBOLD.deriveFont(12f),
                () -> {
                    String pkgName = Overlays.prompt(this, "Expo Install", "Enter npm/Expo package name (e.g. expo-haptics)", "");
                    if (pkgName != null && !pkgName.isBlank()) {
                        runScriptInTerminal.accept("npx expo install " + pkgName.trim() + "\r");
                    }
                }
            );
            expoInstall.setAlignmentX(Component.LEFT_ALIGNMENT);
            expoInstall.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
            list.add(Box.createVerticalStrut(6));
            list.add(expoInstall);
        }
        if (!found) {
            JLabel empty = new JLabel("No scripts found in package.json");
            empty.setFont(NativeCoreTheme.UI.deriveFont(12f));
            empty.setForeground(NativeCoreTheme.DIM);
            empty.setBorder(new EmptyBorder(6, 6, 6, 6));
            list.add(empty);
        }
        JScrollPane scroll = new JScrollPane(list);
        NativeCoreTheme.styleScrollPane(scroll);
        scriptsHost.add(scroll, BorderLayout.CENTER);
        scriptsHost.revalidate();
        scriptsHost.repaint();
    }

    private JButton makeScriptRow(String name, String cmd) {
        Icon idleIcon = NativeCoreTheme.svg("icons/play.svg", 11, NativeCoreTheme.META_GRAY);
        Icon hoverIcon = NativeCoreTheme.svg("icons/play.svg", 11, NativeCoreTheme.EMERALD);
        JButton row = NativeCoreTheme.pillButton(
            name,
            idleIcon,
            new Color(0, 0, 0, 0),
            NativeCoreTheme.ELEVATED_HOVER,
            NativeCoreTheme.TEXT,
            NativeCoreTheme.UI.deriveFont(12.5f),
            () -> runScriptInTerminal.accept("npm run " + name + "\r")
        );
        row.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { row.setIcon(hoverIcon); }
            @Override public void mouseExited(MouseEvent e) { row.setIcon(idleIcon); }
        });
        row.setHorizontalAlignment(SwingConstants.LEFT);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setPreferredSize(new Dimension(180, 24));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
        row.setToolTipText("Run: " + cmd);
        return row;
    }

    private JButton createLocateButton() {
        final float[] hover = {0f};
        JButton btn = new JButton() {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (hover[0] > 0.01f) {
                    g.setColor(NativeCoreTheme.blend(new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, hover[0]));
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                }
                g.setColor(hover[0] > 0.5f ? Color.WHITE : NativeCoreTheme.ICON_DEFAULT);
                g.setStroke(new BasicStroke(1.3f));
                int cx = getWidth() / 2, cy = getHeight() / 2;
                g.drawOval(cx - 5, cy - 5, 10, 10);
                g.fillOval(cx - 2, cy - 2, 4, 4);
                g.drawLine(cx, cy - 7, cx, cy - 5);
                g.drawLine(cx, cy + 5, cx, cy + 7);
                g.drawLine(cx - 7, cy, cx - 5, cy);
                g.drawLine(cx + 5, cy, cx + 7, cy);
                g.dispose();
            }
        };
        NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(btn, p -> hover[0] = p);
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
            @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
        });
        btn.setToolTipText("Locate Open File");
        btn.setFocusPainted(false);
        btn.setFocusable(false);
        btn.setBorderPainted(false);
        btn.setContentAreaFilled(false);
        btn.setPreferredSize(new Dimension(26, 26));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addActionListener(e -> {
            String cur = currentFileSupplier.get();
            if (cur != null) locateFile(cur);
        });
        return btn;
    }

    private JButton createCollapseAllButton() {
        final float[] hover = {0f};
        JButton btn = new JButton() {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (hover[0] > 0.01f) {
                    g.setColor(NativeCoreTheme.blend(new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, hover[0]));
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                }
                g.setColor(hover[0] > 0.5f ? Color.WHITE : NativeCoreTheme.ICON_DEFAULT);
                g.setStroke(new BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int cx = getWidth() / 2, cy = getHeight() / 2;
                g.drawPolyline(new int[]{cx - 4, cx, cx + 4}, new int[]{cy - 1, cy - 5, cy - 1}, 3);
                g.drawPolyline(new int[]{cx - 4, cx, cx + 4}, new int[]{cy + 2, cy + 6, cy + 2}, 3);
                g.dispose();
            }
        };
        NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(btn, p -> hover[0] = p);
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
            @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
        });
        btn.setToolTipText("Collapse All");
        btn.setFocusPainted(false);
        btn.setFocusable(false);
        btn.setBorderPainted(false);
        btn.setContentAreaFilled(false);
        btn.setPreferredSize(new Dimension(26, 26));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addActionListener(e -> collapseAll());
        return btn;
    }

    private static List<String> runGit(Path dir, String... args) {
        List<String> out = new ArrayList<>();
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add("git");
            cmd.add("-C");
            cmd.add(dir.toString());
            cmd.addAll(List.of(args));
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            try (var reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = reader.readLine()) != null) if (!line.isBlank()) out.add(line);
            }
            p.waitFor();
        } catch (Exception ignored) { }
        return out;
    }

    private static void deleteRecursive(Path target) throws IOException {
        if (Files.isDirectory(target)) {
            try (var walk = Files.walk(target)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        } else {
            Files.deleteIfExists(target);
        }
    }

    private static void revealInExplorer(Path target) {
        try {
            if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
                new ProcessBuilder("explorer.exe", "/select,\"" + target.toAbsolutePath() + "\"").start();
            } else if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(Files.isDirectory(target) ? target.toFile() : target.getParent().toFile());
            }
        } catch (Exception ignored) { }
    }

    private static void populate(DefaultMutableTreeNode parent, Path dir, int depth) {
        if (depth > 8) return;
        try (var entries = Files.list(dir)) {
            entries.filter(p -> !SKIP.contains(p.getFileName().toString()))
                .filter(p -> !Files.isSymbolicLink(p))
                .sorted(Comparator.comparing((Path p) -> !Files.isDirectory(p))
                    .thenComparing(p -> p.getFileName().toString().toLowerCase()))
                .limit(600)
                .forEach(p -> {
                    DefaultMutableTreeNode node = new DefaultMutableTreeNode(p);
                    parent.add(node);
                    if (Files.isDirectory(p)) populate(node, p, depth + 1);
                });
        } catch (Exception ignored) { }
    }

    private final class ExplorerTree extends JTree {
        ExplorerTree(TreeNode root) { super(root); }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            if (hoveredRow >= 0 && hoveredRow < getRowCount() && !isRowSelected(hoveredRow) && workspace != null) {
                Rectangle b = getRowBounds(hoveredRow);
                if (b != null) {
                    g.setColor(NativeCoreTheme.ELEVATED_HOVER);
                    g.fillRoundRect(6, b.y + 1, Math.max(0, getWidth() - 12), b.height - 2, 12, 12);
                }
            }
            int[] selected = workspace == null ? null : getSelectionRows();
            if (selected != null) {
                g.setColor(NativeCoreTheme.SELECTION_BG);
                for (int row : selected) {
                    Rectangle b = getRowBounds(row);
                    if (b != null) {
                        g.fillRoundRect(6, b.y + 1, Math.max(0, getWidth() - 12), b.height - 2, 12, 12);
                    }
                }
            }

            // JetBrains Tree.hash subtle vertical indent guides (16px per folder depth)
            if (workspace != null) {
                g.setColor(NativeCoreTheme.INDENT_GUIDE);
                Insets ins = getInsets();
                int step = 16;
                for (int row = 0; row < getRowCount(); row++) {
                    TreePath path = getPathForRow(row);
                    Rectangle b = getRowBounds(row);
                    if (path == null || b == null) continue;
                    int depth = path.getPathCount() - 1;
                    for (int d = 1; d < depth; d++) {
                        int gx = ins.left + d * step + 7;
                        g.drawLine(gx, b.y, gx, b.y + b.height - 1);
                    }
                }
            }
            g.dispose();
            super.paintComponent(graphics);
        }
    }
}
