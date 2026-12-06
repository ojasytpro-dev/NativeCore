package com.nativecore.ui;

import com.formdev.flatlaf.FlatClientProperties;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Authentic JetBrains New UI Welcome Launchpad:
 * Left navigation rail (#25272D) + Right content stage (#18191D) for Projects, Customize, Environment, and Keymap.
 */
public final class LaunchpadPanel extends JPanel {
    private static final Color[] BADGE_COLORS = {
        Color.decode("#3574F0"),
        Color.decode("#2AACB8"),
        Color.decode("#57965C"),
        Color.decode("#C77DBB"),
        Color.decode("#CF8E6D")
    };

    private final Consumer<Path> onOpenProject;
    private final Runnable onBrowseFolder;
    private final Runnable onNewProject;
    private final Runnable onCloneRepo;
    private final Consumer<Path> onRemoveRecent;
    private final Function<Path, String> sdkBadgeResolver;
    private final Consumer<Overlays.EditorPrefs> onApplyPrefs;

    private final CardLayout stageCards = new CardLayout();
    private final JPanel stageHost = new JPanel(stageCards);
    private final List<NavItem> navItems = new ArrayList<>();
    private final JPanel projectListPanel = new JPanel();
    private final JTextField searchField = new JTextField();
    private final JPanel windowButtonsPlaceholder = new JPanel();
    private final JPanel envListPanel = new JPanel();
    private final JLabel engineFooterLabel = new JLabel("Engine ready");

    private List<Path> allProjects = new ArrayList<>();
    private Overlays.EditorPrefs currentPrefs = new Overlays.EditorPrefs(13, 2, true, false, true);

    public LaunchpadPanel(
        Consumer<Path> onOpenProject,
        Runnable onBrowseFolder,
        Runnable onNewProject,
        Runnable onCloneRepo,
        Consumer<Path> onRemoveRecent,
        Function<Path, String> sdkBadgeResolver,
        Consumer<Overlays.EditorPrefs> onApplyPrefs
    ) {
        super(new BorderLayout(0, 0));
        this.onOpenProject = onOpenProject;
        this.onBrowseFolder = onBrowseFolder;
        this.onNewProject = onNewProject;
        this.onCloneRepo = onCloneRepo;
        this.onRemoveRecent = onRemoveRecent;
        this.sdkBadgeResolver = sdkBadgeResolver;
        this.onApplyPrefs = onApplyPrefs;

        setBackground(NativeCoreTheme.ISLAND);

        // Left Sidebar (#25272D)
        JPanel sidebar = new JPanel(new BorderLayout());
        sidebar.setBackground(NativeCoreTheme.CANVAS);
        sidebar.setPreferredSize(new Dimension(232, 1));
        sidebar.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 0, 1, NativeCoreTheme.HAIRLINE),
            new EmptyBorder(16, 12, 14, 12)
        ));

        JPanel brandRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        brandRow.setOpaque(false);
        brandRow.setBorder(new EmptyBorder(4, 4, 18, 4));
        brandRow.add(new JLabel(new NativeCoreLogo(28)));

        JPanel brandText = new JPanel();
        brandText.setLayout(new BoxLayout(brandText, BoxLayout.Y_AXIS));
        brandText.setOpaque(false);
        JLabel appTitle = new JLabel("NativeCore");
        appTitle.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(14.5f));
        appTitle.setForeground(NativeCoreTheme.TEXT);
        JLabel appSub = new JLabel("React Native Studio");
        appSub.setFont(NativeCoreTheme.UI.deriveFont(11f));
        appSub.setForeground(NativeCoreTheme.META_GRAY);
        brandText.add(appTitle);
        brandText.add(appSub);
        brandRow.add(brandText);
        sidebar.add(brandRow, BorderLayout.NORTH);

        JPanel navList = new JPanel();
        navList.setLayout(new BoxLayout(navList, BoxLayout.Y_AXIS));
        navList.setOpaque(false);
        navList.add(makeNav("Projects", "icons/explorer.svg", true));
        navList.add(Box.createVerticalStrut(3));
        navList.add(makeNav("Customize", "icons/settings.svg", false));
        navList.add(Box.createVerticalStrut(3));
        navList.add(makeNav("Environment", "icons/stethoscope.svg", false));
        navList.add(Box.createVerticalStrut(3));
        navList.add(makeNav("Keymap", "icons/keyboard.svg", false));
        sidebar.add(navList, BorderLayout.CENTER);

        engineFooterLabel.setFont(NativeCoreTheme.UI.deriveFont(11f));
        engineFooterLabel.setForeground(NativeCoreTheme.META_GRAY);
        engineFooterLabel.setBorder(new EmptyBorder(8, 6, 0, 6));
        sidebar.add(engineFooterLabel, BorderLayout.SOUTH);

        // Right Stage (#18191D)
        JPanel rightWrap = new JPanel(new BorderLayout(0, 0));
        rightWrap.setBackground(NativeCoreTheme.ISLAND);

        JPanel windowStrip = new JPanel(new BorderLayout());
        windowStrip.setOpaque(false);
        windowStrip.setPreferredSize(new Dimension(1, 32));
        windowButtonsPlaceholder.setOpaque(false);
        windowButtonsPlaceholder.setPreferredSize(new Dimension(138, 28));
        windowButtonsPlaceholder.putClientProperty(FlatClientProperties.FULL_WINDOW_CONTENT_BUTTONS_PLACEHOLDER, "true");
        windowStrip.add(windowButtonsPlaceholder, BorderLayout.EAST);
        rightWrap.add(windowStrip, BorderLayout.NORTH);

        stageHost.setOpaque(false);
        stageHost.add(buildProjectsPage(), "Projects");
        stageHost.add(buildCustomizePage(), "Customize");
        stageHost.add(buildEnvironmentPage(), "Environment");
        stageHost.add(buildKeymapPage(), "Keymap");
        rightWrap.add(stageHost, BorderLayout.CENTER);

        add(sidebar, BorderLayout.WEST);
        add(rightWrap, BorderLayout.CENTER);
    }

    public void setWindowButtonsWidth(int width) {
        if (width > 0) {
            windowButtonsPlaceholder.setPreferredSize(new Dimension(width, 28));
            revalidate();
        }
    }

    public void setEngineSummary(boolean videoOk, boolean serverOk) {
        if (videoOk && serverOk) {
            engineFooterLabel.setText("C++ Engine & Core Server active");
        } else if (serverOk) {
            engineFooterLabel.setText("Core Server active");
        } else {
            engineFooterLabel.setText("Local mode");
        }
    }

    public void setProjects(List<Path> projects) {
        this.allProjects = projects == null ? new ArrayList<>() : new ArrayList<>(projects);
        renderProjectRows();
    }

    public void setEditorPrefs(Overlays.EditorPrefs prefs) {
        if (prefs != null) this.currentPrefs = prefs;
    }

    private NavItem makeNav(String title, String iconRes, boolean selected) {
        NavItem item = new NavItem(title, iconRes, selected, () -> {
            for (NavItem n : navItems) n.setSelected(n.title.equals(title));
            stageCards.show(stageHost, title);
            if ("Environment".equals(title)) refreshEnvironment();
        });
        navItems.add(item);
        return item;
    }

    private JPanel buildProjectsPage() {
        JPanel page = new JPanel(new BorderLayout(0, 0));
        page.setOpaque(false);
        page.setBorder(new EmptyBorder(4, 24, 18, 24));

        // Header bar: Search field left + New Project / Open / Get from VCS right
        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setOpaque(false);
        header.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, NativeCoreTheme.HAIRLINE),
            new EmptyBorder(0, 0, 12, 0)
        ));

        JPanel searchBox = new JPanel(new BorderLayout(8, 0)) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(Color.decode("#22242A"));
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                g.setColor(Color.decode("#30333C"));
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);
                g.dispose();
            }
        };
        searchBox.setOpaque(false);
        searchBox.setPreferredSize(new Dimension(240, 30));
        searchBox.setBorder(new EmptyBorder(0, 9, 0, 8));
        searchBox.add(new JLabel(NativeCoreTheme.svg("icons/search.svg", 13, NativeCoreTheme.MUTED)), BorderLayout.WEST);

        searchField.setOpaque(false);
        searchField.setBorder(BorderFactory.createEmptyBorder());
        searchField.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
        searchField.setForeground(NativeCoreTheme.TEXT);
        searchField.setCaretColor(NativeCoreTheme.ACCENT);
        searchField.putClientProperty("JTextField.placeholderText", "Search projects");
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { renderProjectRows(); }
            public void removeUpdate(DocumentEvent e) { renderProjectRows(); }
            public void changedUpdate(DocumentEvent e) { renderProjectRows(); }
        });
        searchBox.add(searchField, BorderLayout.CENTER);
        header.add(searchBox, BorderLayout.WEST);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actions.setOpaque(false);
        actions.add(launchpadButton("New Project", true, onNewProject));
        actions.add(launchpadButton("Open", false, onBrowseFolder));
        actions.add(launchpadButton("Get from VCS", false, onCloneRepo));
        header.add(actions, BorderLayout.EAST);
        page.add(header, BorderLayout.NORTH);

        projectListPanel.setLayout(new BoxLayout(projectListPanel, BoxLayout.Y_AXIS));
        projectListPanel.setOpaque(false);
        projectListPanel.setBorder(new EmptyBorder(10, 0, 8, 0));

        JScrollPane scroll = new JScrollPane(projectListPanel);
        NativeCoreTheme.styleScrollPane(scroll);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        page.add(scroll, BorderLayout.CENTER);
        return page;
    }

    private void renderProjectRows() {
        projectListPanel.removeAll();
        String q = searchField.getText().trim().toLowerCase(Locale.ROOT);
        int shown = 0;
        for (Path p : allProjects) {
            String name = p.getFileName() == null ? p.toString() : p.getFileName().toString();
            String full = p.toString();
            if (!q.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(q) && !full.toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            shown++;
            String badge = sdkBadgeResolver != null ? sdkBadgeResolver.apply(p) : "";
            projectListPanel.add(buildProjectRow(p, name, full, badge));
            projectListPanel.add(Box.createVerticalStrut(3));
        }

        if (shown == 0) {
            JPanel empty = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 48));
            empty.setOpaque(false);
            JLabel lbl = new JLabel(q.isEmpty() ? "No recent React Native workspaces — click Open or New Project" : "No matching projects");
            lbl.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
            lbl.setForeground(NativeCoreTheme.META_GRAY);
            empty.add(lbl);
            projectListPanel.add(empty);
        }
        projectListPanel.revalidate();
        projectListPanel.repaint();
    }

    private JPanel buildProjectRow(Path path, String name, String fullPath, String sdkBadge) {
        final float[] hover = {0f};
        JPanel row = new JPanel(new BorderLayout(12, 0)) {
            @Override protected void paintComponent(Graphics graphics) {
                if (hover[0] > 0.01f) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(NativeCoreTheme.blend(new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, hover[0]));
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                    g.dispose();
                }
            }
        };
        row.setOpaque(false);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 54));
        row.setPreferredSize(new Dimension(520, 54));
        row.setBorder(new EmptyBorder(8, 10, 8, 10));
        row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        // Project Monogram Square Badge
        Color badgeColor = BADGE_COLORS[Math.abs(name.hashCode()) % BADGE_COLORS.length];
        String letter = name.isBlank() ? "N" : name.substring(0, 1).toUpperCase(Locale.ROOT);
        JLabel monogram = new JLabel(letter, SwingConstants.CENTER) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(badgeColor);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                g.dispose();
                super.paintComponent(graphics);
            }
        };
        monogram.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(13f));
        monogram.setForeground(Color.WHITE);
        monogram.setPreferredSize(new Dimension(30, 30));

        JPanel badgeWrap = new JPanel(new GridBagLayout());
        badgeWrap.setOpaque(false);
        badgeWrap.add(monogram);
        row.add(badgeWrap, BorderLayout.WEST);

        // Name + SDK metadata + path
        JPanel info = new JPanel();
        info.setLayout(new BoxLayout(info, BoxLayout.Y_AXIS));
        info.setOpaque(false);

        JPanel topLine = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        topLine.setOpaque(false);
        topLine.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel titleLbl = new JLabel(name);
        titleLbl.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(13f));
        titleLbl.setForeground(NativeCoreTheme.TEXT);
        topLine.add(titleLbl);
        if (sdkBadge != null && !sdkBadge.isBlank()) {
            JLabel sdkLbl = new JLabel("   " + sdkBadge);
            sdkLbl.setFont(NativeCoreTheme.UI.deriveFont(11f));
            sdkLbl.setForeground(NativeCoreTheme.META_GRAY);
            topLine.add(sdkLbl);
        }

        JLabel pathLbl = new JLabel(fullPath);
        pathLbl.setFont(NativeCoreTheme.UI.deriveFont(11.5f));
        pathLbl.setForeground(NativeCoreTheme.META_GRAY);
        pathLbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        info.add(topLine);
        info.add(Box.createVerticalStrut(2));
        info.add(pathLbl);
        row.add(info, BorderLayout.CENTER);

        // Subtle Remove from recent on hover
        JButton removeBtn = NativeCoreTheme.iconButton(
            "icons/close.svg", 12, "Remove from Recent Projects",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED, () -> onRemoveRecent.accept(path)
        );
        removeBtn.setVisible(false);
        row.add(removeBtn, BorderLayout.EAST);

        NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(row, p -> hover[0] = p);
        row.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) {
                anim.setHovered(true);
                removeBtn.setVisible(true);
            }
            @Override public void mouseExited(MouseEvent e) {
                Point pt = SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), row);
                if (!row.contains(pt)) {
                    anim.setHovered(false);
                    removeBtn.setVisible(false);
                }
            }
            @Override public void mouseClicked(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e)) onOpenProject.accept(path);
            }
        });
        return row;
    }

    private static JButton launchpadButton(String text, boolean primary, Runnable action) {
        final float[] hover = {0f};
        Color bg = primary ? NativeCoreTheme.ELEVATED : NativeCoreTheme.ISLAND;
        Color hoverBg = primary ? NativeCoreTheme.ELEVATED_HOVER : Color.decode("#23262E");
        Color border = primary ? NativeCoreTheme.ELEVATED_ACTIVE : Color.decode("#30343F");

        JButton btn = new JButton(text) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(NativeCoreTheme.blend(bg, hoverBg, hover[0]));
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                g.setColor(border);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);
                g.dispose();
                super.paintComponent(graphics);
            }
        };
        NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(btn, p -> hover[0] = p);
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
            @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
        });
        btn.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(12f));
        btn.setForeground(NativeCoreTheme.TEXT);
        btn.setFocusPainted(false);
        btn.setFocusable(false);
        btn.setBorderPainted(false);
        btn.setContentAreaFilled(false);
        btn.setOpaque(false);
        btn.setBorder(new EmptyBorder(0, 12, 0, 12));
        btn.setPreferredSize(new Dimension(btn.getPreferredSize().width, 28));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addActionListener(e -> action.run());
        return btn;
    }

    private JPanel buildCustomizePage() {
        JPanel page = new JPanel(new BorderLayout(0, 16));
        page.setOpaque(false);
        page.setBorder(new EmptyBorder(6, 26, 24, 26));

        JLabel title = new JLabel("Editor Preferences");
        title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(15f));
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
        page.setBorder(new EmptyBorder(6, 26, 24, 26));

        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        JLabel title = new JLabel("SDK & Native Toolchain");
        title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(15f));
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
                boolean dllExists = Files.isRegularFile(Path.of("nativecore-engine/build/libnativecore_engine.dll"))
                    || Files.isRegularFile(Path.of("../nativecore-engine/build/libnativecore_engine.dll"));
                rows.add(new String[]{"C++ Native Engine", dllExists ? "libnativecore_engine.dll" : "Not found", dllExists ? "OK" : "WARN"});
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
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
                String line = reader.readLine();
                p.waitFor();
                if (line != null && !line.isBlank()) {
                    return new String[]{label, line.trim(), "OK"};
                }
            }
        } catch (Exception ignored) { }
        return new String[]{label, "Not detected on PATH", "WARN"};
    }

    private JPanel buildKeymapPage() {
        JPanel page = new JPanel(new BorderLayout(0, 14));
        page.setOpaque(false);
        page.setBorder(new EmptyBorder(6, 26, 24, 26));

        JLabel title = new JLabel("Keymap Quick Reference");
        title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(15f));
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

    private static final class NavItem extends JPanel {
        final String title;
        private final JLabel label;
        private boolean selected;
        private float hover;

        NavItem(String title, String iconRes, boolean selected, Runnable onClick) {
            super(new FlowLayout(FlowLayout.LEFT, 10, 6));
            this.title = title;
            this.selected = selected;
            setOpaque(false);
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
            setPreferredSize(new Dimension(200, 32));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            label = new JLabel(title, NativeCoreTheme.svg(iconRes, 15, selected ? Color.WHITE : NativeCoreTheme.ICON_DEFAULT), SwingConstants.LEFT);
            label.setFont(selected ? NativeCoreTheme.UI_SEMIBOLD.deriveFont(13f) : NativeCoreTheme.UI.deriveFont(13f));
            label.setForeground(selected ? Color.WHITE : NativeCoreTheme.TEXT);
            label.setIconTextGap(9);
            add(label);

            NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(this, p -> hover = p);
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
                @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
                @Override public void mousePressed(MouseEvent e) {
                    if (SwingUtilities.isLeftMouseButton(e)) onClick.run();
                }
            });
        }

        void setSelected(boolean selected) {
            this.selected = selected;
            label.setFont(selected ? NativeCoreTheme.UI_SEMIBOLD.deriveFont(13f) : NativeCoreTheme.UI.deriveFont(13f));
            label.setForeground(selected ? Color.WHITE : NativeCoreTheme.TEXT);
            repaint();
        }

        @Override protected void paintComponent(Graphics graphics) {
            if (selected || hover > 0.01f) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(selected
                    ? NativeCoreTheme.SELECTION_BG
                    : NativeCoreTheme.blend(new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, hover));
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                g.dispose();
            }
        }
    }
}
