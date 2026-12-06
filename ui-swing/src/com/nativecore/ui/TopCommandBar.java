package com.nativecore.ui;

import com.formdev.flatlaf.FlatClientProperties;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Compact workbench header. Controls retain their native keyboard and accessibility behavior. */
public final class TopCommandBar extends JPanel {
    private final JButton workspaceButton;
    private final JLabel branchLabel = new JLabel();
    private final JLabel sdkLabel = new JLabel();
    private final JButton targetButton;
    private final JButton metroButton;
    private final JButton runButton;
    private final JButton reloadButton;
    private final JPanel windowControlsPlaceholder = new JPanel();
    private final ProjectHeaderTint projectTint = new ProjectHeaderTint();
    private Path projectRoot;
    private boolean metroRunning;
    private Runnable onOpenSettings = () -> { };

    public TopCommandBar(JPopupMenu appMenu, Consumer<Component> openWorkspaceMenu,
        Consumer<Component> openTargetMenu, Runnable openCommandPalette, Runnable runAndroid,
        Runnable reloadJs, Runnable startMetro, Runnable stopMetro) {
        super(new BorderLayout(8, 0));
        setBackground(NativeCoreTheme.CANVAS);
        setPreferredSize(new Dimension(1, 44));
        setBorder(new EmptyBorder(5, 10, 5, 0));
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        left.setOpaque(false);
        JButton product = new JButton(new NativeCoreLogo(26));
        product.putClientProperty("JButton.buttonType", "toolBarButton");
        product.setToolTipText("NativeCore · Main menu");
        product.setPreferredSize(new Dimension(30, 32));
        product.addActionListener(event -> appMenu.show(product, 0, product.getHeight()));
        left.add(product);
        workspaceButton = control("NativeCore", "icons/chevron-down.svg");
        workspaceButton.setHorizontalTextPosition(SwingConstants.RIGHT);
        workspaceButton.setFont(NativeCoreTheme.UI_SEMIBOLD);
        workspaceButton.setToolTipText("Open or switch workspace");
        workspaceButton.addActionListener(event -> openWorkspaceMenu.accept(workspaceButton));
        left.add(workspaceButton);
        branchLabel.setIcon(NativeCoreTheme.svg("icons/git-branch.svg", 14, NativeCoreTheme.MUTED));
        branchLabel.setIconTextGap(6);
        branchLabel.setFont(NativeCoreTheme.UI.deriveFont(12f));
        branchLabel.setForeground(NativeCoreTheme.MUTED);
        left.add(branchLabel);
        sdkLabel.setFont(NativeCoreTheme.UI.deriveFont(11f));
        sdkLabel.setForeground(NativeCoreTheme.DIM);
        sdkLabel.setBorder(new EmptyBorder(0, 5, 0, 0));
        left.add(sdkLabel);
        add(left, BorderLayout.WEST);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        actions.setOpaque(false);
        targetButton = control("Android", "icons/chevron-down.svg");
        targetButton.setHorizontalTextPosition(SwingConstants.LEFT);
        targetButton.setToolTipText("Run configuration");
        targetButton.addActionListener(event -> openTargetMenu.accept(targetButton));
        actions.add(targetButton);
        metroButton = control("Start Metro", "icons/package.svg");
        metroButton.setToolTipText("Start or stop the Metro bundler");
        metroButton.addActionListener(event -> { if (metroRunning) stopMetro.run(); else startMetro.run(); });
        actions.add(metroButton);
        runButton = control("Run Android", "icons/play.svg");
        runButton.putClientProperty("JButton.buttonType", null);
        runButton.setBackground(NativeCoreTheme.ACCENT);
        runButton.setForeground(Color.WHITE);
        runButton.setIcon(NativeCoreTheme.svg("icons/play.svg", 13, Color.WHITE));
        runButton.setToolTipText("Run on Android · Shift+F10");
        runButton.addActionListener(event -> runAndroid.run());
        actions.add(runButton);
        reloadButton = NativeCoreTheme.iconButton("icons/refresh.svg", 15, "Reload JavaScript bundle", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, reloadJs);
        reloadButton.setPreferredSize(new Dimension(28, 32));
        actions.add(reloadButton);
        JButton search = NativeCoreTheme.iconButton("icons/search.svg", 16, "Search files and actions · Ctrl+K / Double Shift", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, openCommandPalette);
        search.setPreferredSize(new Dimension(28, 32));
        actions.add(search);
        JButton settings = NativeCoreTheme.iconButton("icons/settings.svg", 16, "Editor settings · Ctrl+,", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, () -> onOpenSettings.run());
        settings.setPreferredSize(new Dimension(28, 32));
        actions.add(settings);
        windowControlsPlaceholder.setOpaque(false);
        windowControlsPlaceholder.setPreferredSize(new Dimension(138, 32));
        windowControlsPlaceholder.putClientProperty(FlatClientProperties.FULL_WINDOW_CONTENT_BUTTONS_PLACEHOLDER, "true");
        actions.add(windowControlsPlaceholder);
        add(actions, BorderLayout.EAST);
        setMetroRunning(false, false);
    }

    private static JButton control(String text, String icon) {
        JButton button = new JButton(text, NativeCoreTheme.svg(icon, 13, NativeCoreTheme.ICON_DEFAULT));
        button.setFont(NativeCoreTheme.UI.deriveFont(12f));
        button.setIconTextGap(7);
        button.setMargin(new Insets(6, 10, 6, 10));
        button.setBackground(NativeCoreTheme.ELEVATED);
        button.setForeground(NativeCoreTheme.TEXT);
        button.putClientProperty(FlatClientProperties.STYLE, "arc: 8; borderWidth: 0; focusWidth: 1");
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.setOpaque(false);
        return button;
    }

    void setProjectAccent(Path root) {
        projectRoot = root;
        projectTint.select(root);
        workspaceButton.setToolTipText(root == null ? "Open or switch workspace" : root.toString());
        repaint();
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        // Same project-avatar center used by ProjectWidgetGradientLocationService.
        int center = SwingUtilities.convertPoint(workspaceButton,
            workspaceButton.getInsets().left + 10, 0, this).x;
        Window window = SwingUtilities.getWindowAncestor(this);
        projectTint.paint((Graphics2D) graphics, getBackground(), center, getWidth(), getHeight(),
            window == null || window.isActive());
    }

    public void setOnOpenSettings(Runnable action) { onOpenSettings = action == null ? () -> { } : action; }

    public void setWindowButtonsWidth(int width) {
        windowControlsPlaceholder.setPreferredSize(new Dimension(Math.max(0, width), 32));
        revalidate();
    }

    public void setWorkspace(String name, String sdkBadge, String branch, boolean clean) {
        String project = name == null || name.isBlank() ? "NativeCore" : name;
        if (projectRoot != null) workspaceButton.setIcon(ProjectHeaderTint.projectIcon(projectRoot,
            project.substring(0, 1).toUpperCase(java.util.Locale.ROOT), 20));
        workspaceButton.setText(project.length() > 23 ? project.substring(0, 22) + "…" : project);
        workspaceButton.setText(workspaceButton.getText() + " ▾");
        branchLabel.setText(branch == null || branch.isBlank() ? "No Git" : branch);
        branchLabel.setToolTipText("Current branch" + (clean ? " · Working tree clean" : " · Uncommitted changes"));
        sdkLabel.setText(sdkBadge);
        sdkLabel.setVisible(sdkBadge != null && !sdkBadge.isBlank());
        revalidate();
    }

    public void setTargetName(String name) {
        String target = name == null || name.isBlank() ? "Android" : name;
        targetButton.setText(target.length() > 15 ? target.substring(0, 14) + "…" : target);
        targetButton.setToolTipText("Run configuration · " + target);
        revalidate();
    }

    public void setMetroRunning(boolean running, boolean hasWorkspace) {
        metroRunning = running;
        metroButton.setText(running ? "Stop Metro" : "Start Metro");
        metroButton.setIcon(NativeCoreTheme.svg(running ? "icons/stop.svg" : "icons/package.svg", 13,
            running ? NativeCoreTheme.EMERALD : NativeCoreTheme.ICON_DEFAULT));
        metroButton.setEnabled(hasWorkspace);
        runButton.setEnabled(hasWorkspace);
        reloadButton.setEnabled(hasWorkspace && running);
    }
}
