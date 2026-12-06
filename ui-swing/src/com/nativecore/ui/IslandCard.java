package com.nativecore.ui;

import javax.swing.JPanel;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;

/** Shared rounded surface and hairline border for floating panels. */
public class IslandCard extends JPanel {
    private static final int ARC = NativeCoreTheme.ISLAND_RADIUS * 2;

    public IslandCard(LayoutManager layout) {
        super(layout);
        setOpaque(false);
        setBackground(NativeCoreTheme.ISLAND);
    }

    @Override protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(getBackground());
        g.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), ARC, ARC));
        g.dispose();
    }

    @Override protected void paintChildren(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        Shape originalClip = g.getClip();
        g.clip(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), ARC, ARC));
        super.paintChildren(g);

        if (!NativeCoreTheme.isWindowFocused()) {
            g.setColor(new Color(0x26, 0x28, 0x2E, 22));
            g.fillRect(0, 0, getWidth(), getHeight());
        }
        g.setClip(originalClip);
        g.setColor(NativeCoreTheme.ISLAND_BORDER);
        g.setStroke(new BasicStroke(1f));
        g.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, ARC, ARC));
        g.dispose();
    }
}
