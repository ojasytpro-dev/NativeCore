package com.nativecore.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** JetBrains StripeToolbar container (38px wide on MainWindow canvas, toolbar-selected-bg-active #3871E1 toggles). */
public final class ToolRail extends JPanel {
    public ToolRail() {
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setBackground(NativeCoreTheme.CANVAS);
        setPreferredSize(new Dimension(NativeCoreTheme.TOOL_STRIP_WIDTH, 1));
    }

    public RailToggle addToggle(String iconResource, String tooltip, boolean selected, Runnable onClick) {
        RailToggle toggle = new RailToggle(iconResource, tooltip, selected, onClick);
        add(Box.createVerticalStrut(4));
        add(toggle);
        return toggle;
    }

    public void addAction(String iconResource, String tooltip, Runnable onClick) {
        JButton btn = NativeCoreTheme.iconButton(iconResource, 16, tooltip, new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, onClick);
        btn.setPreferredSize(new Dimension(32, 32));
        btn.setMaximumSize(new Dimension(32, 32));
        btn.setAlignmentX(Component.CENTER_ALIGNMENT);
        add(btn);
        add(Box.createVerticalStrut(4));
    }

    public void addSeparator() {
        JComponent sep = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                g.setColor(NativeCoreTheme.PILL_BORDER);
                g.fillRect(10, 4, Math.max(8, getWidth() - 20), 1);
            }
        };
        sep.setPreferredSize(new Dimension(NativeCoreTheme.TOOL_STRIP_WIDTH, 9));
        sep.setMaximumSize(new Dimension(NativeCoreTheme.TOOL_STRIP_WIDTH, 9));
        sep.setAlignmentX(Component.CENTER_ALIGNMENT);
        add(sep);
    }

    public void addSpacer() {
        add(Box.createVerticalGlue());
    }

    public static final class RailToggle extends JToggleButton {
        private final Icon normalIcon;
        private final Icon activeIcon;
        private float hover;

        RailToggle(String resource, String tooltip, boolean selected, Runnable onClick) {
            super(NativeCoreTheme.svg(resource, 16, NativeCoreTheme.ICON_DEFAULT), selected);
            this.normalIcon = NativeCoreTheme.svg(resource, 16, NativeCoreTheme.ICON_DEFAULT);
            this.activeIcon = NativeCoreTheme.svg(resource, 16, NativeCoreTheme.FOCUS_BLUE);
            setIcon(selected ? activeIcon : normalIcon);
            setToolTipText(tooltip);
            setFocusPainted(false);
            setFocusable(false);
            setBorderPainted(false);
            setContentAreaFilled(false);
            setOpaque(false);
            setPreferredSize(new Dimension(32, 32));
            setMaximumSize(new Dimension(32, 32));
            setAlignmentX(Component.CENTER_ALIGNMENT);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(this, p -> hover = p);
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
                @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
            });
            addActionListener(e -> onClick.run());
        }

        @Override public void setSelected(boolean selected) {
            super.setSelected(selected);
            setIcon(selected ? activeIcon : normalIcon);
            repaint();
        }

        @Override protected void paintComponent(Graphics graphics) {
            if (isSelected() || hover > 0.01f) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(isSelected()
                    ? NativeCoreTheme.TOOL_SELECTED_BG
                    : NativeCoreTheme.blend(new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, hover));
                g.fillRoundRect(1, 1, getWidth() - 2, getHeight() - 2, 12, 12);
                g.dispose();
            }
            super.paintComponent(graphics);
        }
    }
}
