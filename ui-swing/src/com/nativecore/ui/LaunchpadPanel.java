package com.nativecore.ui;

import com.formdev.flatlaf.FlatClientProperties;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/** Project launcher with keyboard navigation and the same visual language as the workbench. */
public final class LaunchpadPanel extends JPanel {
    private final Consumer<Path> onOpenProject;
    private final Runnable onBrowseFolder;
    private final Runnable onNewProject;
    private final Runnable onCloneRepo;
    private final Consumer<Path> onRemoveRecent;
    private final Function<Path, String> sdkBadgeResolver;
    private final Consumer<Overlays.EditorPrefs> onApplyPrefs;
    private final CardLayout stageCards = new CardLayout();
    private final JPanel stageHost = new JPanel(stageCards);
    private final Map<String, JButton> navigation = new LinkedHashMap<>();
    private final JTextField searchField = new JTextField();
    private final JPanel windowButtonsPlaceholder = new JPanel();
    private final JPanel envListPanel = new JPanel();
    private final JLabel engineFooterLabel = new JLabel("Local workspace");
    private final JLabel projectCount = new JLabel();
    private final JLabel emptyLabel = new JLabel("Your next app starts here.", SwingConstants.CENTER);
    private final DefaultListModel<Path> projectModel = new DefaultListModel<>();
    private final JList<Path> projectList = new JList<>(projectModel);
    private final Map<Path, String> sdkBadges = new LinkedHashMap<>();
    private final JPanel projectBody = new JPanel(new CardLayout());
    private List<Path> allProjects = List.of();
    private String selectedPage = "Projects";
    private int hoveredProject = -1;
    private boolean engineAvailable;
    private SwingWorker<Map<Path, String>, Void> metadataWorker;
    private Overlays.EditorPrefs currentPrefs = new Overlays.EditorPrefs(13, 2, true, false, true);

    public LaunchpadPanel(Consumer<Path> onOpenProject, Runnable onBrowseFolder,
        Runnable onNewProject, Runnable onCloneRepo, Consumer<Path> onRemoveRecent,
        Function<Path, String> sdkBadgeResolver, Consumer<Overlays.EditorPrefs> onApplyPrefs) {
        super(new BorderLayout(6, 0));
        this.onOpenProject = onOpenProject;
        this.onBrowseFolder = onBrowseFolder;
        this.onNewProject = onNewProject;
        this.onCloneRepo = onCloneRepo;
        this.onRemoveRecent = onRemoveRecent;
        this.sdkBadgeResolver = sdkBadgeResolver;
        this.onApplyPrefs = onApplyPrefs;
        setBackground(NativeCoreTheme.CANVAS);
        setBorder(new EmptyBorder(0, 8, 8, 8));

        JPanel sidebar = new JPanel(new BorderLayout());
        sidebar.setOpaque(false);
        sidebar.setPreferredSize(new Dimension(204, 1));
        sidebar.setBorder(new EmptyBorder(38, 14, 12, 14));
        JPanel brand = new JPanel(new BorderLayout(12, 0));
        brand.setOpaque(false);
        brand.setBorder(new EmptyBorder(0, 2, 32, 0));
        brand.add(new JLabel(new NativeCoreLogo(38)), BorderLayout.WEST);
        JPanel wordmark = new JPanel(new GridLayout(2, 1, 0, 2));
        wordmark.setOpaque(false);
        wordmark.add(label("NativeCore", 18, true, NativeCoreTheme.TEXT));
        wordmark.add(label("React Native & Expo", 11, false, NativeCoreTheme.MUTED));
        brand.add(wordmark);
        sidebar.add(brand, BorderLayout.NORTH);

        JPanel links = new JPanel();
        links.setOpaque(false);
        links.setLayout(new BoxLayout(links, BoxLayout.Y_AXIS));
        links.add(navButton("Projects", "icons/explorer.svg", () -> showPage("Projects")));
        links.add(Box.createVerticalStrut(6));
        links.add(navButton("New Expo app", "icons/package.svg", onNewProject));
        links.add(Box.createVerticalStrut(24));
        links.add(navButton("Customize", "icons/settings.svg", () -> showPage("Customize")));
        links.add(Box.createVerticalStrut(6));
        links.add(navButton("Environment", "icons/stethoscope.svg", () -> {
            showPage("Environment");
            refreshEnvironment();
        }));
        links.add(Box.createVerticalStrut(6));
        links.add(navButton("Keyboard shortcuts", "icons/keyboard.svg", () -> showPage("Keymap")));
        sidebar.add(links);
        JPanel footer = new JPanel(new GridLayout(2, 1, 0, 8));
        footer.setOpaque(false);
        footer.add(label("v0.3.0", 11, false, NativeCoreTheme.MUTED));
        footer.add(label("Ctrl+,  Settings", 11, false, NativeCoreTheme.DIM));
        sidebar.add(footer, BorderLayout.SOUTH);
        add(sidebar, BorderLayout.WEST);

        JPanel right = new JPanel(new BorderLayout());
        right.setOpaque(false);
        JPanel titleStrip = new JPanel(new BorderLayout());
        titleStrip.setOpaque(false);
        titleStrip.setPreferredSize(new Dimension(1, 38));
        windowButtonsPlaceholder.setOpaque(false);
        windowButtonsPlaceholder.setPreferredSize(new Dimension(138, 32));
        windowButtonsPlaceholder.putClientProperty(FlatClientProperties.FULL_WINDOW_CONTENT_BUTTONS_PLACEHOLDER, "true");
        titleStrip.add(windowButtonsPlaceholder, BorderLayout.EAST);
        right.add(titleStrip, BorderLayout.NORTH);
        IslandCard content = new IslandCard(new BorderLayout());
        content.setBorder(new EmptyBorder(26, 28, 20, 28));
        stageHost.setOpaque(false);
        stageHost.add(buildProjectsPage(), "Projects");
        stageHost.add(buildCustomizePage(), "Customize");
        stageHost.add(buildEnvironmentPage(), "Environment");
        stageHost.add(buildKeymapPage(), "Keymap");
        content.add(stageHost);
        right.add(content);
        add(right);
        showPage("Projects");
        renderProjectRows();
        addHierarchyListener(event -> {
            if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && isShowing()) {
                SwingUtilities.invokeLater(() -> searchField.requestFocusInWindow());
            }
        });
    }

    private static JLabel label(String text, float size, boolean bold, Color color) {
        JLabel label = new JLabel(text);
        label.setFont((bold ? NativeCoreTheme.UI_SEMIBOLD : NativeCoreTheme.UI).deriveFont(size));
        label.setForeground(color);
        return label;
    }

    private JButton navButton(String title, String resource, Runnable action) {
        JButton button = new JButton(title, NativeCoreTheme.svg(resource, 16, NativeCoreTheme.ICON_DEFAULT));
        button.setHorizontalAlignment(SwingConstants.LEFT);
        button.setIconTextGap(10);
        button.setFont(NativeCoreTheme.UI);
        button.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        button.setPreferredSize(new Dimension(180, 36));
        button.setAlignmentX(LEFT_ALIGNMENT);
        button.setMargin(new Insets(6, 10, 6, 8));
        button.putClientProperty(FlatClientProperties.STYLE, "arc: 8; borderWidth: 0; focusWidth: 1");
        button.addActionListener(event -> action.run());
        navigation.put(title, button);
        return button;
    }

    private void showPage(String page) {
        selectedPage = page;
        stageCards.show(stageHost, page);
        navigation.forEach((name, button) -> {
            boolean active = name.equals(page) || (name.equals("Keyboard shortcuts") && page.equals("Keymap"));
            button.setBackground(active ? NativeCoreTheme.STRIP_ACTIVE : NativeCoreTheme.CANVAS);
            button.setForeground(active ? Color.WHITE : NativeCoreTheme.MUTED);
            button.setFont(active ? NativeCoreTheme.UI_SEMIBOLD : NativeCoreTheme.UI);
        });
        if (page.equals("Projects")) SwingUtilities.invokeLater(() -> searchField.requestFocusInWindow());
    }

    public void setWindowButtonsWidth(int width) {
        windowButtonsPlaceholder.setPreferredSize(new Dimension(Math.max(0, width), 32));
        revalidate();
    }

    public void setEngineSummary(boolean videoOk, boolean serverOk) {
        engineAvailable = videoOk;
        engineFooterLabel.setText(serverOk ? (videoOk ? "Core engine connected" : "Core server connected") : "Local mode");
        engineFooterLabel.setIcon(NativeCoreTheme.svg("icons/" + (serverOk ? "play.svg" : "folder.svg"), 12,
            serverOk ? NativeCoreTheme.EMERALD : NativeCoreTheme.MUTED));
    }

    public void setEditorPrefs(Overlays.EditorPrefs prefs) {
        if (prefs == null) return;
        currentPrefs = prefs;
        Component old = stageHost.getComponent(1);
        stageHost.remove(old);
        stageHost.add(buildCustomizePage(), "Customize", 1);
        stageCards.show(stageHost, selectedPage);
    }

    public void setProjects(List<Path> projects) {
        allProjects = projects == null ? List.of() : List.copyOf(projects);
        renderProjectRows();
        if (metadataWorker != null) metadataWorker.cancel(true);
        List<Path> snapshot = allProjects;
        metadataWorker = new SwingWorker<>() {
            @Override protected Map<Path, String> doInBackground() {
                Map<Path, String> result = new LinkedHashMap<>();
                if (sdkBadgeResolver != null) for (Path path : snapshot) {
                    if (isCancelled()) break;
                    result.put(path, sdkBadgeResolver.apply(path));
                }
                return result;
            }
            @Override protected void done() {
                if (isCancelled()) return;
                try { sdkBadges.clear(); sdkBadges.putAll(get()); projectList.repaint(); }
                catch (Exception ignored) { }
            }
        };
        metadataWorker.execute();
    }

    private JPanel buildProjectsPage() {
        JPanel page = new JPanel(new BorderLayout(0, 24));
        page.setOpaque(false);
        JPanel heading = new JPanel(new BorderLayout(0, 20));
        heading.setOpaque(false);
        JPanel titles = new JPanel(new GridLayout(2, 1, 0, 7));
        titles.setOpaque(false);
        titles.add(label("Projects", 25, true, NativeCoreTheme.TEXT));
        titles.add(label("Your React Native workspaces, ready to build.", 12, false, NativeCoreTheme.MUTED));
        heading.add(titles, BorderLayout.NORTH);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        actions.setOpaque(false);
        actions.add(launchpadButton("New Expo project", true, onNewProject));
        actions.add(launchpadButton("Open folder", false, onBrowseFolder));
        actions.add(launchpadButton("Clone repository", false, onCloneRepo));
        heading.add(actions);
        page.add(heading, BorderLayout.NORTH);

        JPanel recent = new JPanel(new BorderLayout(0, 12));
        recent.setOpaque(false);
        JPanel listHeader = new JPanel(new BorderLayout(12, 0));
        listHeader.setOpaque(false);
        JPanel caption = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 5));
        caption.setOpaque(false);
        caption.add(label("Recent workspaces", 12, true, NativeCoreTheme.TEXT));
        projectCount.setFont(NativeCoreTheme.UI.deriveFont(11f));
        projectCount.setForeground(NativeCoreTheme.DIM);
        caption.add(projectCount);
        listHeader.add(caption, BorderLayout.WEST);
        searchField.setPreferredSize(new Dimension(220, 32));
        searchField.setMinimumSize(new Dimension(100, 32));
        searchField.putClientProperty("JTextField.placeholderText", "Filter projects…");
        searchField.putClientProperty("JTextField.leadingIcon", NativeCoreTheme.svg("icons/search.svg", 14, NativeCoreTheme.MUTED));
        searchField.getAccessibleContext().setAccessibleName("Filter recent projects");
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { renderProjectRows(); }
            public void removeUpdate(DocumentEvent e) { renderProjectRows(); }
            public void changedUpdate(DocumentEvent e) { renderProjectRows(); }
        });
        searchField.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent event) {
                int selected = projectList.getSelectedIndex();
                switch (event.getKeyCode()) {
                    case KeyEvent.VK_DOWN -> projectList.setSelectedIndex(Math.min(projectModel.size() - 1, selected + 1));
                    case KeyEvent.VK_UP -> projectList.setSelectedIndex(Math.max(0, selected - 1));
                    case KeyEvent.VK_ENTER -> openSelectedProject();
                    case KeyEvent.VK_ESCAPE -> searchField.setText("");
                    default -> { return; }
                }
                projectList.ensureIndexIsVisible(projectList.getSelectedIndex());
                event.consume();
            }
        });
        listHeader.add(searchField, BorderLayout.EAST);
        recent.add(listHeader, BorderLayout.NORTH);
        projectList.setBackground(NativeCoreTheme.ISLAND);
        projectList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        projectList.setFixedCellHeight(78);
        projectList.setCellRenderer(this::renderProject);
        projectList.setFocusable(true);
        projectList.getAccessibleContext().setAccessibleName("Recent workspaces. Enter to open, Delete to remove from recents.");
        projectList.addMouseMotionListener(new MouseMotionAdapter() {
            @Override public void mouseMoved(MouseEvent event) {
                hoveredProject = projectList.locationToIndex(event.getPoint());
                projectList.repaint();
            }
        });
        projectList.addMouseListener(new MouseAdapter() {
            @Override public void mouseExited(MouseEvent event) { hoveredProject = -1; projectList.repaint(); }
            @Override public void mouseClicked(MouseEvent event) {
                int index = projectList.locationToIndex(event.getPoint());
                if (!SwingUtilities.isLeftMouseButton(event) || index < 0 || !projectList.getCellBounds(index, index).contains(event.getPoint())) return;
                Path path = projectModel.get(index);
                if (event.getX() >= projectList.getWidth() - 36) onRemoveRecent.accept(path);
                else onOpenProject.accept(path);
            }
        });
        projectList.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "openWorkspace");
        projectList.getActionMap().put("openWorkspace", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { openSelectedProject(); }
        });
        projectList.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "removeRecent");
        projectList.getActionMap().put("removeRecent", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                if (projectList.getSelectedValue() != null) onRemoveRecent.accept(projectList.getSelectedValue());
            }
        });
        projectList.setToolTipText("Click or press Enter to open. × removes the workspace from recents.");
        JScrollPane scroll = new JScrollPane(projectList);
        NativeCoreTheme.styleScrollPane(scroll);
        projectBody.setOpaque(false);
        projectBody.add(scroll, "list");
        JPanel empty = new JPanel(new GridBagLayout());
        empty.setOpaque(false);
        JPanel emptyStack = new JPanel(new GridLayout(3, 1, 0, 14));
        emptyStack.setOpaque(false);
        emptyLabel.setFont(NativeCoreTheme.UI.deriveFont(22f));
        emptyLabel.setForeground(NativeCoreTheme.MUTED);
        emptyStack.add(emptyLabel);
        emptyStack.add(launchpadButton("Open a project folder", true, onBrowseFolder));
        emptyStack.add(label("Expo and React Native CLI projects supported", 11, false, NativeCoreTheme.DIM));
        empty.add(emptyStack);
        projectBody.add(empty, "empty");
        recent.add(projectBody);
        page.add(recent);
        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(false);
        footer.setBorder(new EmptyBorder(8, 0, 0, 0));
        engineFooterLabel.setFont(NativeCoreTheme.UI.deriveFont(11f));
        engineFooterLabel.setForeground(NativeCoreTheme.MUTED);
        engineFooterLabel.setIconTextGap(7);
        footer.add(engineFooterLabel, BorderLayout.WEST);
        footer.add(label("↑ ↓ Select    Enter Open", 11, false, NativeCoreTheme.DIM), BorderLayout.EAST);
        page.add(footer, BorderLayout.SOUTH);
        return page;
    }

    private void renderProjectRows() {
        Path selected = projectList.getSelectedValue();
        projectModel.clear();
        String query = searchField.getText().strip().toLowerCase(Locale.ROOT);
        for (Path path : allProjects) {
            if (query.isEmpty() || path.toString().toLowerCase(Locale.ROOT).contains(query)) projectModel.addElement(path);
        }
        projectCount.setText(Integer.toString(projectModel.size()));
        projectList.setSelectedValue(selected, false);
        if (projectList.getSelectedIndex() < 0 && !projectModel.isEmpty()) projectList.setSelectedIndex(0);
        emptyLabel.setText(query.isEmpty() ? "Your next app starts here." : "No projects match your search.");
        ((CardLayout) projectBody.getLayout()).show(projectBody, projectModel.isEmpty() ? "empty" : "list");
    }

    private void openSelectedProject() {
        Path selected = projectList.getSelectedValue();
        if (selected != null) onOpenProject.accept(selected);
    }

    private Component renderProject(JList<? extends Path> list, Path path, int index, boolean selected, boolean focused) {
        JPanel row = new JPanel(new BorderLayout(14, 0)) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (selected || index == hoveredProject) {
                    g.setColor(selected ? NativeCoreTheme.SELECTION_BG : NativeCoreTheme.ELEVATED);
                    g.fillRoundRect(0, 2, getWidth(), getHeight() - 4, 14, 14);
                }
                g.dispose();
            }
        };
        row.setOpaque(false);
        row.setBorder(new EmptyBorder(14, 12, 14, 10));
        String name = path.getFileName() == null ? path.toString() : path.getFileName().toString();
        String[] words = name.split("[-_\\s]+");
        String monogram = name.isBlank() ? "NC" : name.substring(0, 1).toUpperCase(Locale.ROOT);
        if (words.length > 1 && !words[words.length - 1].isEmpty()) monogram += words[words.length - 1].substring(0, 1).toUpperCase(Locale.ROOT);
        JLabel avatar = new JLabel(ProjectHeaderTint.projectIcon(path, monogram, 42));
        row.add(avatar, BorderLayout.WEST);
        JPanel info = new JPanel(new GridLayout(2, 1, 0, 6));
        info.setOpaque(false);
        JPanel title = new JPanel(new BorderLayout(8, 0));
        title.setOpaque(false);
        title.add(label(name, 13, true, NativeCoreTheme.TEXT));
        String sdk = sdkBadges.getOrDefault(path, "");
        if (sdk != null && !sdk.isBlank()) title.add(label(sdk, 11, false, NativeCoreTheme.MUTED), BorderLayout.EAST);
        info.add(title);
        JLabel location = label(path.toString(), 11, false, NativeCoreTheme.MUTED);
        location.setFont(NativeCoreTheme.MONO.deriveFont(10.5f));
        info.add(location);
        row.add(info);
        JLabel close = new JLabel(selected || index == hoveredProject ? "×" : "", SwingConstants.CENTER);
        close.setForeground(NativeCoreTheme.MUTED);
        close.setFont(NativeCoreTheme.UI.deriveFont(18f));
        close.setPreferredSize(new Dimension(20, 28));
        row.add(close, BorderLayout.EAST);
        return row;
    }

    private static JButton launchpadButton(String text, boolean primary, Runnable action) {
        JButton button = new JButton(text);
        button.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(12f));
        button.setBackground(primary ? NativeCoreTheme.ACCENT : NativeCoreTheme.ELEVATED);
        button.setForeground(primary ? Color.WHITE : NativeCoreTheme.TEXT);
        button.setMargin(new Insets(7, 13, 7, 13));
        button.putClientProperty(FlatClientProperties.STYLE, "arc: 8; borderWidth: 0; focusWidth: 1");
        button.addActionListener(event -> action.run());
        return button;
    }

    private JPanel buildCustomizePage() {
        JPanel page = new JPanel(new BorderLayout(0, 16));
        page.setOpaque(false);
        page.setBorder(new EmptyBorder(0, 0, 0, 0));

        JLabel title = new JLabel("Editor Preferences");
        title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(22f));
        title.setForeground(NativeCoreTheme.TEXT);
        page.add(title, BorderLayout.NORTH);

        JPanel form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.setOpaque(false);

        JSpinner fontSpinner = new JSpinner(new SpinnerNumberModel(currentPrefs.fontSize(), 10, 24, 1));
        JSpinner tabSpinner = new JSpinner(new SpinnerNumberModel(currentPrefs.tabSize(), 2, 8, 2));
        JCheckBox guidesBox = new JCheckBox("Show vertical indent guides", currentPrefs.indentGuides());
        JCheckBox wrapBox = new JCheckBox("Soft-wrap long lines", currentPrefs.wordWrap());
        JCheckBox gutterBox = new JCheckBox("Show line numbers & code folding", currentPrefs.lineNumbers());

        for (JCheckBox cb : List.of(guidesBox, wrapBox, gutterBox)) {
            cb.setOpaque(false);
            cb.setForeground(NativeCoreTheme.TEXT);
            cb.setFont(NativeCoreTheme.UI);
            cb.setAlignmentX(Component.LEFT_ALIGNMENT);
        }

        Runnable apply = () -> {
            currentPrefs = new Overlays.EditorPrefs(
                (Integer) fontSpinner.getValue(),
                (Integer) tabSpinner.getValue(),
                guidesBox.isSelected(),
                wrapBox.isSelected(),
                gutterBox.isSelected()
            );
            onApplyPrefs.accept(currentPrefs);
        };

        fontSpinner.addChangeListener(e -> apply.run());
        tabSpinner.addChangeListener(e -> apply.run());
        guidesBox.addActionListener(e -> apply.run());
        wrapBox.addActionListener(e -> apply.run());
        gutterBox.addActionListener(e -> apply.run());

        form.add(prefRow("JetBrains Mono font size", fontSpinner));
        form.add(Box.createVerticalStrut(10));
        form.add(prefRow("Indent width (spaces)", tabSpinner));
        form.add(Box.createVerticalStrut(16));
        form.add(guidesBox);
        form.add(Box.createVerticalStrut(8));
        form.add(wrapBox);
        form.add(Box.createVerticalStrut(8));
        form.add(gutterBox);

        page.add(form, BorderLayout.CENTER);
        return page;
    }

    private static JPanel prefRow(String label, JComponent control) {
        JPanel r = new JPanel(new BorderLayout(16, 0));
        r.setOpaque(false);
        r.setMaximumSize(new Dimension(420, 32));
        r.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel l = new JLabel(label);
        l.setFont(NativeCoreTheme.UI);
        l.setForeground(NativeCoreTheme.TEXT);
        control.setPreferredSize(new Dimension(76, 28));
        r.add(l, BorderLayout.WEST);
        r.add(control, BorderLayout.EAST);
        return r;
    }

    private JPanel buildEnvironmentPage() {
        JPanel page = new JPanel(new BorderLayout(0, 14));
        page.setOpaque(false);
        page.setBorder(new EmptyBorder(0, 0, 0, 0));

        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        JLabel title = new JLabel("SDK & Native Toolchain");
        title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(22f));
        title.setForeground(NativeCoreTheme.TEXT);
        top.add(title, BorderLayout.WEST);
        top.add(launchpadButton("Re-check", false, this::refreshEnvironment), BorderLayout.EAST);
        page.add(top, BorderLayout.NORTH);

        envListPanel.setLayout(new BoxLayout(envListPanel, BoxLayout.Y_AXIS));
        envListPanel.setOpaque(false);
        page.add(envListPanel, BorderLayout.CENTER);
        return page;
    }

    private void refreshEnvironment() {
        envListPanel.removeAll();
        JLabel loading = new JLabel("Checking toolchain...");
        loading.setFont(NativeCoreTheme.UI);
        loading.setForeground(NativeCoreTheme.META_GRAY);
        envListPanel.add(loading);
        envListPanel.revalidate();
        envListPanel.repaint();

        new SwingWorker<List<String[]>, Void>() {
            @Override protected List<String[]> doInBackground() {
                List<String[]> rows = new ArrayList<>();
                rows.add(new String[]{"Java Runtime", System.getProperty("java.version"), "OK"});
                rows.add(probeCommand("Node.js", "node", "-v"));
                rows.add(probeCommand("npm CLI", "cmd", "/c", "npm", "-v"));
                rows.add(probeCommand("Android ADB", "adb", "version"));
                boolean dllExists = engineAvailable;
                rows.add(new String[]{"C++ Native Engine", dllExists ? "libnativecore_engine.dll" : "Unavailable", dllExists ? "OK" : "WARN"});
                return rows;
            }

            @Override protected void done() {
                envListPanel.removeAll();
                try {
                    for (String[] row : get()) {
                        JPanel r = new JPanel(new BorderLayout(12, 0));
                        r.setOpaque(false);
                        r.setBorder(BorderFactory.createCompoundBorder(
                            BorderFactory.createMatteBorder(0, 0, 1, 0, NativeCoreTheme.HAIRLINE),
                            new EmptyBorder(9, 2, 9, 2)
                        ));
                        r.setMaximumSize(new Dimension(540, 40));
                        r.setAlignmentX(Component.LEFT_ALIGNMENT);

                        JLabel name = new JLabel(row[0]);
                        name.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(12.5f));
                        name.setForeground(NativeCoreTheme.TEXT);

                        JLabel val = new JLabel(row[1]);
                        val.setFont(NativeCoreTheme.MONO.deriveFont(11.5f));
                        val.setForeground("OK".equals(row[2]) ? NativeCoreTheme.EMERALD : NativeCoreTheme.META_GRAY);

                        r.add(name, BorderLayout.WEST);
                        r.add(val, BorderLayout.EAST);
                        envListPanel.add(r);
                    }
                } catch (Exception ignored) { }
                envListPanel.revalidate();
                envListPanel.repaint();
            }
        }.execute();
    }

    private static String[] probeCommand(String label, String... cmd) {
        Process process = null;
        try {
            process = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            if (!process.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)) {
                return new String[]{label, "Check timed out · try Re-check", "WARN"};
            }
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream()))) {
                String line = reader.readLine();
                if (process.exitValue() == 0 && line != null && !line.isBlank()) {
                    return new String[]{label, line.trim(), "OK"};
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException ignored) {
        } finally {
            if (process != null && process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
        return new String[]{label, "Not detected on PATH", "WARN"};
    }

    private JPanel buildKeymapPage() {
        JPanel page = new JPanel(new BorderLayout(0, 14));
        page.setOpaque(false);
        page.setBorder(new EmptyBorder(0, 0, 0, 0));

        JLabel title = new JLabel("Keymap Quick Reference");
        title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(22f));
        title.setForeground(NativeCoreTheme.TEXT);
        page.add(title, BorderLayout.NORTH);

        String[][] rows = {
            {"Search Everywhere (Files & Actions)", "Double Shift / Ctrl+K"},
            {"Open Workspace Folder", "Ctrl+O"},
            {"Save Active File", "Ctrl+S"},
            {"Close Active Tab", "Ctrl+W"},
            {"Find in Active File", "Ctrl+F"},
            {"Go to Line : Column", "Ctrl+G"},
            {"Run on Android Device", "Shift+F10"},
            {"Toggle Project Tool Window", "Alt+1"},
            {"Toggle Terminal", "Alt+F12"},
            {"Zoom Editor Font", "Ctrl+= / Ctrl+- / Ctrl+0"}
        };

        JPanel list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setOpaque(false);
        for (String[] pair : rows) {
            JPanel r = new JPanel(new BorderLayout(12, 0));
            r.setOpaque(false);
            r.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, NativeCoreTheme.HAIRLINE),
                new EmptyBorder(8, 2, 8, 2)
            ));
            r.setMaximumSize(new Dimension(540, 36));
            r.setAlignmentX(Component.LEFT_ALIGNMENT);

            JLabel l = new JLabel(pair[0]);
            l.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
            l.setForeground(NativeCoreTheme.TEXT);

            JLabel k = new JLabel(pair[1]);
            k.setFont(NativeCoreTheme.MONO.deriveFont(11.5f));
            k.setForeground(NativeCoreTheme.META_GRAY);

            r.add(l, BorderLayout.WEST);
            r.add(k, BorderLayout.EAST);
            list.add(r);
        }
        page.add(list, BorderLayout.CENTER);
        return page;
    }

}
