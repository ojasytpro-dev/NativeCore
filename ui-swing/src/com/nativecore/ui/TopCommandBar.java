package com.nativecore.ui;

import com.formdev.flatlaf.FlatClientProperties;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.file.Path;
import java.util.function.Consumer;

/**
 * Authentic JetBrains New UI Top Main Toolbar (40px height on #2B2D30):
 * Left: NativeCore mark + Project widget + Git Branch widget.
 * Right: Segmented JetBrains Run Widget (Target, green Play, Reload, Metro, Stop) + Search Everywhere + Notifications + Window Controls.
 */
public final class TopCommandBar extends JPanel {
    private static final Color PILL_TEXT = NativeCoreTheme.color("#DFE1E5");

    private final WorkspacePill workspacePill;
    private final BranchPill branchPill = new BranchPill();
    private final MetroPill metroPill;
    private final JButton stopButton;
    private final JLabel targetLabel = new JLabel("Android App");
    private final JPanel windowControlsPlaceholder = new JPanel();
    private final ProjectHeaderTint projectTint = new ProjectHeaderTint();
    private boolean metroRunning;
    private Runnable onOpenSettings = () -> { };

    public TopCommandBar(
        JPopupMenu appMenu,
        Consumer<Component> openWorkspaceMenu,
        Consumer<Component> openTargetMenu,
        Runnable openCommandPalette,
        Runnable runAndroid,
        Runnable reloadJs,
        Runnable startMetro,
        Runnable stopMetro
    ) {
        super(new BorderLayout(8, 0));
        setBackground(NativeCoreTheme.CANVAS);
        setOpaque(true);
        setPreferredSize(new Dimension(1, 38));

        // Left Group: 24x24 NC Product Badge + Project Widget + Git Branch Widget
        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 4));
        left.setOpaque(false);

        JButton logoBtn = new JButton(new NcProductBadge());
        logoBtn.setToolTipText("Main Menu");
        logoBtn.setFocusPainted(false);
        logoBtn.setFocusable(false);
        logoBtn.setBorderPainted(false);
        logoBtn.setContentAreaFilled(false);
        logoBtn.setBorder(new EmptyBorder(2, 4, 2, 2));
        logoBtn.setPreferredSize(new Dimension(28, 28));
        logoBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        logoBtn.addActionListener(e -> appMenu.show(logoBtn, 0, logoBtn.getHeight() + 4));
        left.add(logoBtn);

        workspacePill = new WorkspacePill("NativeCore", openWorkspaceMenu);
        left.add(workspacePill);
        left.add(branchPill);

        // Right Group: JetBrains Run Widget + Search Everywhere + Notifications + Window Controls
        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 4));
        right.setOpaque(false);

        JPanel runWidget = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        runWidget.setOpaque(false);
        runWidget.setBorder(new EmptyBorder(0, 2, 0, 2));

        JPanel targetPill = createTargetPill(openTargetMenu);

        JButton playBtn = tintedIconButton(
            "icons/play.svg", 15, "Run 'Android App' (Shift+F10)",
            NativeCoreTheme.EXPUI_GREEN, Color.decode("#6FBF73"), runAndroid
        );
        playBtn.setPreferredSize(new Dimension(26, 26));

        JButton reloadBtn = NativeCoreTheme.iconButton(
            "icons/refresh.svg", 14, "Reload JS (R)",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, reloadJs
        );
        reloadBtn.setPreferredSize(new Dimension(26, 26));

        metroPill = new MetroPill(() -> {
            if (metroRunning) stopMetro.run();
            else startMetro.run();
        });

        stopButton = tintedIconButton(
            "icons/stop.svg", 13, "Stop Metro Bundler",
            NativeCoreTheme.ROSE, Color.decode("#F87171"), stopMetro
        );
        stopButton.setPreferredSize(new Dimension(26, 26));
        stopButton.setEnabled(false);

        runWidget.add(targetPill);
        runWidget.add(playBtn);
        runWidget.add(reloadBtn);
        runWidget.add(metroPill);
        runWidget.add(stopButton);
        right.add(runWidget);

        JButton searchBtn = NativeCoreTheme.iconButton(
            "icons/search.svg", 15, "Search Everywhere (Ctrl+K / Double Shift)",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, openCommandPalette
        );
        searchBtn.setPreferredSize(new Dimension(26, 26));
        right.add(searchBtn);

        JButton settingsBtn = NativeCoreTheme.iconButton(
            "icons/settings.svg", 15, "Settings",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, () -> onOpenSettings.run()
        );
        settingsBtn.setPreferredSize(new Dimension(26, 26));
        right.add(settingsBtn);

        JButton bellBtn = NativeCoreTheme.iconButton(
            "icons/bell.svg", 14, "Notifications",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, () -> { }
        );
        bellBtn.setPreferredSize(new Dimension(26, 26));
        bellBtn.addActionListener(e -> Overlays.showNotifications(bellBtn));
        right.add(bellBtn);

        windowControlsPlaceholder.setOpaque(false);
        windowControlsPlaceholder.setPreferredSize(new Dimension(138, 28));
        windowControlsPlaceholder.putClientProperty(FlatClientProperties.FULL_WINDOW_CONTENT_BUTTONS_PLACEHOLDER, "true");
        right.add(windowControlsPlaceholder);

        add(left, BorderLayout.WEST);
        add(right, BorderLayout.EAST);
    }

    void setProjectAccent(Path projectRoot) {
        workspacePill.setAccent(projectTint.select(projectRoot));
        repaint();
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        int center = SwingUtilities.convertPoint(workspacePill.badge, workspacePill.badge.getWidth() / 2, 0, this).x;
        Window window = SwingUtilities.getWindowAncestor(this);
        projectTint.paint((Graphics2D) graphics, getBackground(), center, getWidth(), getHeight(),
            window == null || window.isActive());
    }

    private static JButton tintedIconButton(String resource, int size, String tooltip, Color tint, Color hoverTint, Runnable action) {
        Icon normal = NativeCoreTheme.svg(resource, size, tint);
        Icon active = NativeCoreTheme.svg(resource, size, hoverTint);
        final float[] hover = {0f};
        JButton btn = new JButton(normal) {
            @Override protected void paintComponent(Graphics graphics) {
                if (hover[0] > 0.01f && isEnabled()) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(NativeCoreTheme.blend(new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, hover[0]));
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                    g.dispose();
                }
                super.paintComponent(graphics);
            }
        };
        NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(btn, p -> {
            hover[0] = p;
            btn.setIcon(p > 0.5f && btn.isEnabled() ? active : normal);
        });
        btn.setToolTipText(tooltip);
        btn.setFocusPainted(false);
        btn.setFocusable(false);
        btn.setBorderPainted(false);
        btn.setContentAreaFilled(false);
        btn.setOpaque(false);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { if (btn.isEnabled()) anim.setHovered(true); }
            @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
        });
        btn.addActionListener(e -> action.run());
        return btn;
    }

    public void setOnOpenSettings(Runnable action) {
        this.onOpenSettings = action != null ? action : () -> { };
    }

    public void setWindowButtonsWidth(int width) {
        if (width > 0) {
            windowControlsPlaceholder.setPreferredSize(new Dimension(width, 28));
            revalidate();
        }
    }

    public void setWorkspace(String name, String sdkBadge, String branch, boolean clean) {
        workspacePill.setNameText(name == null || name.isBlank() ? "NativeCore" : name, sdkBadge);
        branchPill.setBranch(branch == null || branch.isBlank() ? "master" : branch);
    }

    public void setTargetName(String name) {
        targetLabel.setText(name == null || name.isBlank() ? "Android App" : name);
        revalidate();
    }

    public void setMetroRunning(boolean running, boolean hasWorkspace) {
        this.metroRunning = running;
        metroPill.setRunning(running, hasWorkspace);
        stopButton.setEnabled(hasWorkspace && running);
    }

    private static void paintHeaderPill(Graphics graphics, int w, int h, float hover) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(NativeCoreTheme.blend(NativeCoreTheme.PILL_BG, NativeCoreTheme.ELEVATED_HOVER, hover));
        g.fillRoundRect(0, 0, w, h, 12, 12);
        g.dispose();
    }

    private static void paintProjectControlHover(Graphics graphics, int width, int height, float hover) {
        if (hover <= 0f) return;
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setComposite(AlphaComposite.SrcOver.derive(hover * 0.35f));
        g.setColor(NativeCoreTheme.ELEVATED_HOVER);
        g.fillRoundRect(0, 0, width, height, 12, 12);
        g.dispose();
    }

    private static final class NcProductBadge implements Icon {
        @Override public int getIconWidth() { return 24; }
        @Override public int getIconHeight() { return 24; }

        @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(NativeCoreTheme.ACCENT);
            g.fillRoundRect(x, y, 24, 24, 12, 12); // 6px corner radius
            g.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(Font.BOLD, 10.5f));
            g.setColor(Color.WHITE);
            FontMetrics fm = g.getFontMetrics();
            String text = "NC";
            int tx = x + (24 - fm.stringWidth(text)) / 2;
            int ty = y + (24 - fm.getHeight()) / 2 + fm.getAscent();
            g.drawString(text, tx, ty);
            g.dispose();
        }
    }

    private JPanel createTargetPill(Consumer<Component> onClick) {
        final float[] hover = {0f};
        JPanel pill = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 4)) {
            @Override protected void paintComponent(Graphics graphics) {
                paintHeaderPill(graphics, getWidth(), getHeight(), hover[0]);
            }
        };
        pill.setOpaque(false);
        pill.setBorder(new EmptyBorder(0, 8, 0, 8));
        pill.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        pill.setToolTipText("Select Run Configuration");
        targetLabel.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
        targetLabel.setForeground(PILL_TEXT);
        targetLabel.setIcon(NativeCoreTheme.svg("icons/android.svg", 14, NativeCoreTheme.EMERALD));
        targetLabel.setIconTextGap(6);
        pill.add(targetLabel);
        pill.add(new JLabel(NativeCoreTheme.svg("icons/chevron-down.svg", 11, NativeCoreTheme.MUTED)));
        NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(pill, p -> hover[0] = p);
        pill.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
            @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
            @Override public void mouseClicked(MouseEvent e) { onClick.accept(pill); }
        });
        return pill;
    }

    private static final class WorkspacePill extends JPanel {
        private final JLabel badge;
        private ProjectHeaderTint.Accent accent;
        private final JLabel label;
        private final JLabel sdkTag;
        private float hover;

        WorkspacePill(String name, Consumer<Component> onClick) {
            super(new FlowLayout(FlowLayout.LEFT, 6, 4));
            setOpaque(false);
            setBorder(new EmptyBorder(0, 7, 0, 8));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText("Open / Switch Project");

            badge = new JLabel(monogram(name), SwingConstants.CENTER) {
                @Override protected void paintComponent(Graphics graphics) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    if (accent == null) g.setColor(NativeCoreTheme.ACCENT);
                    else g.setPaint(new GradientPaint(0, 0, accent.avatarStart(),
                        getWidth(), getHeight(), accent.avatarEnd()));
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 7, 7);
                    g.dispose();
                    super.paintComponent(graphics);
                }
            };
            badge.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(11f));
            badge.setForeground(Color.WHITE);
            badge.setPreferredSize(new Dimension(19, 19));

            label = new JLabel(name);
            label.setFont(NativeCoreTheme.UI_SEMIBOLD);
            label.setForeground(PILL_TEXT);

            sdkTag = new JLabel();
            sdkTag.setFont(NativeCoreTheme.UI.deriveFont(11f));
            sdkTag.setForeground(NativeCoreTheme.META_GRAY);
            sdkTag.setBorder(new EmptyBorder(0, 2, 0, 0));
            sdkTag.setVisible(false);

            add(badge);
            add(label);
            add(sdkTag);
            add(new JLabel(NativeCoreTheme.svg("icons/chevron-down.svg", 11, NativeCoreTheme.MUTED)));

            NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(this, p -> hover = p);
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
                @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
                @Override public void mouseClicked(MouseEvent e) { onClick.accept(WorkspacePill.this); }
            });
        }

        void setAccent(ProjectHeaderTint.Accent accent) {
            this.accent = accent;
            badge.repaint();
        }

        void setNameText(String name, String sdkBadge) {
            badge.setText(monogram(name));
            label.setText(name);
            if (sdkBadge != null && !sdkBadge.isBlank()) {
                sdkTag.setText(sdkBadge);
                sdkTag.setVisible(true);
            } else {
                sdkTag.setText("");
                sdkTag.setVisible(false);
            }
            revalidate();
        }

        private static String monogram(String n) {
            return n.isBlank() ? "N" : n.substring(0, 1).toUpperCase();
        }

        @Override protected void paintComponent(Graphics graphics) {
            paintProjectControlHover(graphics, getWidth(), getHeight(), hover);
        }
    }

    private static final class BranchPill extends JPanel {
        private final JLabel label = new JLabel("master", NativeCoreTheme.svg("icons/git-branch.svg", 13, NativeCoreTheme.ICON_DEFAULT), SwingConstants.LEFT);
        private float hover;

        BranchPill() {
            super(new FlowLayout(FlowLayout.LEFT, 5, 4));
            setOpaque(false);
            setBorder(new EmptyBorder(0, 8, 0, 8));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            label.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
            label.setForeground(PILL_TEXT);
            label.setIconTextGap(6);

            add(label);
            add(new JLabel(NativeCoreTheme.svg("icons/chevron-down.svg", 11, NativeCoreTheme.MUTED)));

            NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(this, p -> hover = p);
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
                @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
            });
        }

        void setBranch(String branch) {
            label.setText(branch);
            revalidate();
            repaint();
        }

        @Override protected void paintComponent(Graphics graphics) {
            paintProjectControlHover(graphics, getWidth(), getHeight(), hover);
        }
    }

    private static final class MetroPill extends JPanel {
        private final JLabel label = new JLabel("Metro");
        private boolean running;
        private boolean enabledState = true;
        private float hover;

        MetroPill(Runnable onClick) {
            super(new FlowLayout(FlowLayout.LEFT, 5, 4));
            setOpaque(false);
            setBorder(new EmptyBorder(0, 6, 0, 6));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText("Toggle Metro Bundler");

            JComponent dot = new JComponent() {
                { setPreferredSize(new Dimension(7, 7)); }
                @Override protected void paintComponent(Graphics graphics) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(running ? NativeCoreTheme.EMERALD : NativeCoreTheme.GUTTER);
                    g.fillOval(0, 0, 7, 7);
                    g.dispose();
                }
            };
            label.setFont(NativeCoreTheme.UI.deriveFont(12f));
            label.setForeground(NativeCoreTheme.TEXT);
            add(dot);
            add(label);

            NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(this, p -> hover = p);
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { if (enabledState) anim.setHovered(true); }
                @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
                @Override public void mouseClicked(MouseEvent e) { if (enabledState) onClick.run(); }
            });
        }

        void setRunning(boolean running, boolean hasWorkspace) {
            this.running = running;
            this.enabledState = hasWorkspace;
            label.setText(running ? "Metro running :8081" : "Metro");
            label.setForeground(hasWorkspace ? (running ? NativeCoreTheme.TEXT : NativeCoreTheme.ICON_DEFAULT) : NativeCoreTheme.DIM);
            repaint();
        }

        @Override protected void paintComponent(Graphics graphics) {
            if (hover <= 0.01f) return;
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(NativeCoreTheme.blend(new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, hover));
            g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
            g.dispose();
        }
    }
}
