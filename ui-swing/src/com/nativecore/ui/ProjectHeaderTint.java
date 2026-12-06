// Copyright 2000-2026 JetBrains s.r.o. and contributors.
// SPDX-License-Identifier: Apache-2.0
package com.nativecore.ui;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Component;
import java.awt.GradientPaint;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.Map;
import javax.swing.Icon;

/**
 * Java adaptation of the default IslandsGradientPainter, scoped to NativeCore's toolbar.
 * Upstream: JetBrains/intellij-community at b59090240d7d1f187faeb625d08e58a1e4c6ec4a.
 */
final class ProjectHeaderTint {
    private static final Map<?, ?> PALETTE = NativeCoreTheme.islandsSection("RecentProject");
    private static final int HEIGHT = NativeCoreTheme.uiInt("RecentProject", "MainToolbarGradient.height");
    private static final int WIDTH = NativeCoreTheme.uiInt("RecentProject", "MainToolbarGradient.width");
    private static final float INACTIVE_ALPHA = NativeCoreTheme.uiFloat("Island", "inactiveAlpha");
    private static final int COLOR_COUNT = 9;
    private static final int COBALT_ENTRY = 5;

    record Accent(Color toolbar, Color avatarStart, Color avatarEnd) { }
    private record ImageKey(Color base, Color tint, int leftWidth, int rightWidth, int height) { }

    private Accent accent;
    private ImageKey cachedKey;
    private BufferedImage cachedImage;

    Accent select(Path projectRoot) {
        accent = projectAccent(projectRoot);
        return accent;
    }

    private static Accent projectAccent(Path projectRoot) {
        if (projectRoot == null) return null;

        Path name = projectRoot.getFileName();
        // NativeCore uses workspace identity to keep the same palette entry across launches.
        int index = name != null && "test".equalsIgnoreCase(name.toString())
            ? COBALT_ENTRY : Math.abs(projectRoot.toString().hashCode() % COLOR_COUNT) + 1;
        if (PALETTE.get("Color" + index) instanceof Map<?, ?> entry
                && entry.get("Avatar") instanceof Map<?, ?> avatar
                && entry.get("MainToolbarGradientStart") instanceof String toolbar
                && avatar.get("Start") instanceof String start
                && avatar.get("End") instanceof String end) {
            return new Accent(Color.decode(toolbar), Color.decode(start), Color.decode(end));
        }
        throw new IllegalStateException("Missing upstream project palette entry " + index);
    }

    static Icon projectIcon(Path projectRoot, String monogram, int size) {
        Accent colors = projectAccent(projectRoot);
        return new Icon() {
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
            @Override public void paintIcon(Component component, java.awt.Graphics graphics, int x, int y) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.translate(x, y);
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setPaint(new GradientPaint(0, 0, colors.avatarStart(), size, size, colors.avatarEnd()));
                g.fillRoundRect(0, 0, size, size, size / 3, size / 3);
                g.setColor(NativeCoreTheme.ICON_ACTIVE);
                g.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(size * 0.45f));
                var metrics = g.getFontMetrics();
                g.drawString(monogram, (size - metrics.stringWidth(monogram)) / 2,
                    (size - metrics.getHeight()) / 2 + metrics.getAscent());
                g.dispose();
            }
        };
    }

    void paint(Graphics2D graphics, Color base, int center, int toolbarWidth, int toolbarHeight, boolean active) {
        if (accent == null || toolbarWidth < 2 || toolbarHeight <= 0) return;
        int left = Math.max(0, center);
        double scaleX = graphics.getTransform().getScaleX();
        double scaleY = graphics.getTransform().getScaleY();
        ImageKey key = new ImageKey(base, accent.toolbar(), (int) Math.ceil(left * scaleX),
            (int) Math.ceil(WIDTH * scaleX), (int) Math.ceil(HEIGHT * scaleY));
        if (!key.equals(cachedKey)) {
            cachedImage = render(key);
            cachedKey = key;
        }
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.clipRect(0, 0, toolbarWidth, toolbarHeight);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            if (!active) {
                g.setComposite(AlphaComposite.SrcOver.derive(INACTIVE_ALPHA));
            }
            g.drawImage(cachedImage, 0, 0, left + WIDTH, HEIGHT, null);
        } finally {
            g.dispose();
        }
    }

    private static BufferedImage render(ImageKey key) {
        int width = key.leftWidth() + key.rightWidth();
        BufferedImage image = new BufferedImage(width, key.height(), BufferedImage.TYPE_INT_ARGB);
        int[] base = {key.base().getRed(), key.base().getGreen(), key.base().getBlue()};
        int[] tint = {key.tint().getRed(), key.tint().getGreen(), key.tint().getBlue()};
        double saturation = 0.85 * key.tint().getAlpha() / 255.0;
        double[] horizontal = new double[width * 3];
        for (int channel = 0; channel < 3; channel++) {
            int background = base[channel];
            int foreground = tint[channel];
            // ColorUtil.blendColorsInRgb uses a squared-channel blend for the peak.
            int peak = (int) Math.round(Math.sqrt(background * background * (1 - saturation)
                + foreground * foreground * saturation));
            for (int x = 0; x < width; x++) {
                double sample = x + 0.5;
                double strength = sample < key.leftWidth() ? sample / key.leftWidth()
                    : 1 - (sample - key.leftWidth()) / key.rightWidth();
                horizontal[x * 3 + channel] = background + (peak - background) * strength;
            }
        }

        // IslandsGradientPainter.renderFrameGradientImage: linear fade with error diffusion.
        double[] currentError = new double[width * 3];
        double[] nextError = new double[width * 3];
        int[] row = new int[width];
        for (int y = 0; y < key.height(); y++) {
            double fade = (y + 0.5) / key.height();
            for (int x = 0; x < width; x++) {
                int rgb = 0xFF;
                for (int channel = 0; channel < 3; channel++) {
                    int i = x * 3 + channel;
                    double ideal = horizontal[i] + (base[channel] - horizontal[i]) * fade + currentError[i];
                    int value = Math.clamp((int) Math.round(ideal), 0, 255);
                    double error = ideal - value;
                    rgb = (rgb << 8) | value;
                    if (x + 1 < width) {
                        currentError[i + 3] += error * 7 / 16;
                        nextError[i + 3] += error / 16;
                    }
                    if (x > 0) nextError[i - 3] += error * 3 / 16;
                    nextError[i] += error * 5 / 16;
                }
                row[x] = rgb;
            }
            image.setRGB(0, y, width, 1, row, 0, width);
            double[] previousError = currentError;
            currentError = nextError;
            nextError = previousError;
            java.util.Arrays.fill(nextError, 0);
        }
        return image;
    }
}
