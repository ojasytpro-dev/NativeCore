package com.nativecore.ui;

import javax.swing.Icon;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;

/** Original NativeCore geometric hexagon/cube monogram in electric cobalt (#3B82F6) and cyan (#06B6D4). */
public final class NativeCoreLogo implements Icon {
    private final int size;

    public NativeCoreLogo(int size) {
        this.size = size;
    }

    @Override public int getIconWidth() { return size; }
    @Override public int getIconHeight() { return size; }

    @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.translate(x, y);
        g.scale(size / 32.0, size / 32.0);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        // Dark rounded badge backing
        g.setPaint(new GradientPaint(0, 0, Color.decode("#181B22"), 32, 32, Color.decode("#111318")));
        g.fill(new RoundRectangle2D.Double(1, 1, 30, 30, 9, 9));
        g.setColor(new Color(0x3B, 0x82, 0xF6, 95));
        g.setStroke(new BasicStroke(1f));
        g.draw(new RoundRectangle2D.Double(1.5, 1.5, 29, 29, 8.5, 8.5));

        // Geometric isometric hexagon/cube facets
        // Top facet (cyan -> cobalt)
        Path2D top = new Path2D.Double();
        top.moveTo(16, 5.5);
        top.lineTo(25, 10.5);
        top.lineTo(16, 15.5);
        top.lineTo(7, 10.5);
        top.closePath();
        g.setPaint(new GradientPaint(7, 6, Color.decode("#06B6D4"), 25, 15, Color.decode("#3B82F6")));
        g.fill(top);

        // Left facet (electric cobalt)
        Path2D left = new Path2D.Double();
        left.moveTo(7, 11.8);
        left.lineTo(15.2, 16.4);
        left.lineTo(15.2, 26.2);
        left.lineTo(7, 21.4);
        left.closePath();
        g.setColor(Color.decode("#3B82F6"));
        g.fill(left);

        // Right facet (cyan core glow)
        Path2D right = new Path2D.Double();
        right.moveTo(25, 11.8);
        right.lineTo(25, 21.4);
        right.lineTo(16.8, 26.2);
        right.lineTo(16.8, 16.4);
        right.closePath();
        g.setPaint(new GradientPaint(17, 12, Color.decode("#06B6D4"), 25, 26, Color.decode("#0891B2")));
        g.fill(right);

        // Crisp inner core highlight
        g.setColor(new Color(255, 255, 255, 180));
        g.fillOval(14.5 > 0 ? 14 : 14, 14, 4, 4);
        g.dispose();
    }

    public BufferedImage toImage() {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        paintIcon(null, g, 0, 0);
        g.dispose();
        return img;
    }
}
