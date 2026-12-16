package com.nativecore.ui;

import java.awt.*;
import javax.swing.*;

final class DeviceChrome {
    static final Color CANVAS = new Color(0x101010), PANEL = new Color(0x161616),
        HOVER = new Color(0x1E1E1E), LINE = new Color(0x262626), TEXT = new Color(0xECECEC),
        MUTED = new Color(0x8A8A8A), AMBER = new Color(0xFFC799), MINT = new Color(0x99FFE4);

    static JPanel surface(LayoutManager layout) {
        JPanel p = new JPanel(layout);
        p.setBackground(PANEL);
        return p;
    }

    static JButton button(String title, String tip, Runnable action) {
        JButton b = new JButton(title) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(isSelected() ? getBackground() : getModel().isRollover() ? HOVER : new Color(0,true));
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                if (hasFocus()) {
                    g.setColor(AMBER);
                    g.drawRoundRect(0, 0, getWidth()-1, getHeight()-1, 10, 10);
                }
                g.dispose();
                super.paintComponent(graphics);
            }
        };
        b.setToolTipText(tip);
        b.getAccessibleContext().setAccessibleName(tip);
        b.setBorder(BorderFactory.createEmptyBorder(3, 7, 3, 7));
        b.setOpaque(false);
        b.setContentAreaFilled(false);
        b.setRolloverEnabled(true);
        b.setForeground(TEXT);
        b.setBackground(LINE);
        if (action != null) b.addActionListener(e -> action.run());
        return b;
    }

    static JButton icon(String path, String tip, Runnable action) {
        JButton b = button("", tip, action);
        b.setIcon(NativeCoreTheme.svg(path, 16, TEXT));
        b.setBorder(BorderFactory.createEmptyBorder());
        b.setPreferredSize(new Dimension(24, 24));
        return b;
    }

    static JLabel label(String value, Color color) {
        JLabel l = new JLabel(value);
        l.setForeground(color);
        return l;
    }

    static JScrollPane scroll(JComponent view) {
        JScrollPane pane = new JScrollPane(view);
        pane.setBorder(null);
        pane.getViewport().setBackground(CANVAS);
        return pane;
    }
}
