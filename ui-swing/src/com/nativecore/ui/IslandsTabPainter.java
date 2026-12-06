// Copyright 2000-2025 JetBrains s.r.o. and contributors.
// SPDX-License-Identifier: Apache-2.0
package com.nativecore.ui;

import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;

/**
 * Java adaptation of IslandsTabPainter.paintTab/getColors for top-position tabs
 * without custom file colors. IntelliJ project and JBUI lookups use NativeCore's
 * source theme loader. Source revision b59090240d7d1f187faeb625d08e58a1e4c6ec4a.
 */
final class IslandsTabPainter {
    private IslandsTabPainter() { }

    static void paint(Graphics graphics, int tabWidth, int tabHeight, boolean selected,
                      boolean active, boolean hovered) {
        // Upstream non-compact top-tab geometry and JBUI.MainToolbar.Button.hoverArc.
        double hOffset = 4;
        double vOffset = Math.max(tabHeight - 28, 8);
        double x = hOffset;
        double y = Math.floor(vOffset / 2);
        double width = tabWidth - hOffset * 2;
        double height = tabHeight - vOffset;
        if (width <= 0 || height <= 0) return;

        Color fill = null;
        Color border = null;
        if (selected) {
            if (active) {
                fill = NativeCoreTheme.uiColor("EditorTabs", "underlinedTabBackground");
                border = NativeCoreTheme.uiColor("EditorTabs", "underlinedBorderColor");
            } else {
                fill = NativeCoreTheme.uiColor("EditorTabs", hovered ? "hoverBackground" : "inactiveUnderlinedTabBackground");
                border = NativeCoreTheme.uiColor("EditorTabs", "inactiveUnderlinedTabBorderColor");
            }
        } else if (hovered) {
            fill = NativeCoreTheme.uiColor("EditorTabs", "hoverBackground");
        }

        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        if (fill != null) {
            g.setColor(fill);
            g.fill(new RoundRectangle2D.Double(x, y, width, height, 12, 12));
        }
        if (border != null) {
            g.setColor(border);
            g.draw(new RoundRectangle2D.Double(x + 0.5, y + 0.5, width - 1, height - 1, 12, 12));
        }
        g.dispose();
    }
}
