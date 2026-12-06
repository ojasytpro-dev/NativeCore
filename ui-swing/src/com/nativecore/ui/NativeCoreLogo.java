package com.nativecore.ui;

import com.formdev.flatlaf.extras.FlatSVGIcon;
import javax.swing.Icon;
import java.awt.*;
import java.awt.image.BufferedImage;

/** The NativeCore folded-N mark, shared by the window, toolbar, and launchpad. */
public final class NativeCoreLogo implements Icon {
    private final int size;
    private final FlatSVGIcon icon;

    public NativeCoreLogo(int size) {
        this.size = size;
        icon = new FlatSVGIcon("icons/nativecore.svg", size, size);
    }

    @Override public int getIconWidth() { return size; }
    @Override public int getIconHeight() { return size; }

    @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
        icon.paintIcon(c, graphics, x, y);
    }

    public BufferedImage toImage() {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        paintIcon(null, g, 0, 0);
        g.dispose();
        return img;
    }
}
