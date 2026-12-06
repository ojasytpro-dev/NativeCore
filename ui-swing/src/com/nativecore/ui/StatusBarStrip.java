package com.nativecore.ui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.Objects;

/** Authentic 24px JetBrains New UI Bottom Status Bar on #2B2D30 canvas. */
public final class StatusBarStrip extends JPanel {
    private final Pill branch = new Pill("master", NativeCoreTheme.svg("icons/git-branch.svg", 12, NativeCoreTheme.MUTED));
    private final Pill metro = new Pill("Metro: stopped", null);
    private final Pill device = new Pill("No device connected", NativeCoreTheme.svg("icons/smartphone.svg", 12, NativeCoreTheme.MUTED));
    private final Pill cursor = new Pill("1:1", null);
    private final Pill lineSep = new Pill("LF", null);
    private final Pill encoding = new Pill("UTF-8", null);
    private final Pill indent = new Pill("2 spaces", null);
    private final Pill telemetry = new Pill("", null);
    private final JPanel navigation = new JPanel(new BorderLayout());

    public StatusBarStrip() {
        super(new BorderLayout(12, 0));
        setOpaque(false);
        setPreferredSize(new Dimension(1, 28));
        setMinimumSize(new Dimension(1, 28));
        setBorder(new EmptyBorder(0, 6, 0, 6));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        left.setOpaque(false);
        left.add(branch);
        left.add(metro);
        left.add(device);
        navigation.setOpaque(false);
        navigation.add(left, BorderLayout.EAST);
        add(navigation, BorderLayout.CENTER);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 4));
        right.setOpaque(false);
        telemetry.setVisible(false);
        lineSep.setForegroundColor(NativeCoreTheme.META_GRAY);
        encoding.setForegroundColor(NativeCoreTheme.META_GRAY);
        indent.setForegroundColor(NativeCoreTheme.META_GRAY);
        device.setForegroundColor(NativeCoreTheme.META_GRAY);
        metro.setForegroundColor(NativeCoreTheme.META_GRAY);
        right.add(telemetry);
        right.add(cursor);
        right.add(lineSep);
        right.add(encoding);
        right.add(indent);
        add(right, BorderLayout.EAST);
    }

    void setBreadcrumbs(JComponent breadcrumbs) {
        navigation.add(breadcrumbs, BorderLayout.CENTER);
    }

    public void setActions(Runnable onMetroToggle, Runnable onGoToLine, Runnable onToggleIndent, Runnable onDeviceToggle) {
        metro.setOnClick(onMetroToggle);
        cursor.setOnClick(onGoToLine);
        indent.setOnClick(onToggleIndent);
        device.setOnClick(onDeviceToggle);
    }

    public void setBranch(String name) {
        branch.setText(name == null || name.isBlank() ? "master" : name);
    }

    public void setMetro(boolean running) {
        metro.setText(running ? "\u25CF Metro running :8081" : "Metro stopped");
        metro.setForegroundColor(running ? NativeCoreTheme.EMERALD : NativeCoreTheme.META_GRAY);
    }

    public void setDeviceStatus(String status) {
        device.setText(status == null || status.isBlank() ? "No device connected" : status);
        boolean online = status != null && !status.isBlank() && !status.startsWith("No device") && !status.equals("Offline");
        device.setForegroundColor(online ? NativeCoreTheme.TEXT : NativeCoreTheme.META_GRAY);
    }

    public void setPosition(int line, int col) {
        cursor.setText(line + ":" + col);
    }

    public void setIndent(int spaces) {
        indent.setText(spaces + " spaces");
    }

    public void setStreamTelemetry(String fpsText) {
        if (fpsText == null || fpsText.isBlank()) {
            telemetry.setVisible(false);
        } else {
            telemetry.setText(fpsText);
            telemetry.setForegroundColor(NativeCoreTheme.CYAN);
            telemetry.setVisible(true);
        }
    }

    private static final class Pill extends JPanel {
        private final JLabel label;
        private float hover;
        private Runnable onClick = () -> { };

        Pill(String text, Icon icon) {
            super(new BorderLayout());
            setOpaque(false);
            setBorder(new EmptyBorder(2, 7, 2, 7));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            label = new JLabel(text, icon, SwingConstants.LEFT);
            label.setFont(NativeCoreTheme.UI.deriveFont(12f));
            label.setForeground(NativeCoreTheme.MUTED);
            label.setIconTextGap(5);
            add(label, BorderLayout.CENTER);
            NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(this, p -> hover = p);
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
                @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
                @Override public void mouseClicked(MouseEvent e) { onClick.run(); }
            });
        }

        void setOnClick(Runnable action) { this.onClick = action == null ? () -> { } : action; }
        void setText(String text) {
            if (!Objects.equals(label.getText(), text)) {
                label.setText(text);
            }
        }
        void setForegroundColor(Color c) { label.setForeground(c); }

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
