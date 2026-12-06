package com.nativecore.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** Invisible 6px transparent drag handle between floating IslandCards with #3B82F6 hover indicator. */
public final class CustomSplitHandle extends JPanel {
    public static final int HORIZONTAL = JSplitPane.HORIZONTAL_SPLIT;
    public static final int VERTICAL = JSplitPane.VERTICAL_SPLIT;
    private static final int GAP = NativeCoreTheme.ISLAND_GAP;

    private final int orientation;
    private final Component first;
    private final Component second;
    private final DragHandle handle;
    private final double resizeWeight;
    private int dividerLocation;
    private int lastTotal = -1;
    private Timer animTimer;

    public CustomSplitHandle(int orientation, Component first, Component second, int initialLocation, double resizeWeight) {
        this.orientation = orientation;
        this.first = first;
        this.second = second;
        this.dividerLocation = initialLocation;
        this.resizeWeight = resizeWeight;
        this.handle = new DragHandle();
        setOpaque(false);
        setLayout(new SplitLayout());
        add(first);
        add(handle);
        add(second);
    }

    public void setDividerLocation(int location) {
        if (animTimer != null && animTimer.isRunning()) animTimer.stop();
        this.dividerLocation = location;
        revalidate();
        repaint();
    }

    public int getDividerLocation() {
        return dividerLocation;
    }

    public void animateTo(int targetLocation) {
        if (animTimer != null && animTimer.isRunning()) animTimer.stop();
        int total = orientation == HORIZONTAL ? getWidth() : getHeight();
        int clamped = clampLocation(targetLocation, total);
        int start = dividerLocation;
        if (Math.abs(clamped - start) <= 2) {
            setDividerLocation(clamped);
            return;
        }
        final long startTime = System.currentTimeMillis();
        final int durationMs = 150;
        animTimer = new Timer(12, e -> {
            float t = Math.min(1f, (System.currentTimeMillis() - startTime) / (float) durationMs);
            float eased = 1f - (1f - t) * (1f - t) * (1f - t);
            dividerLocation = Math.round(start + (clamped - start) * eased);
            revalidate();
            repaint();
            if (t >= 1f) ((Timer) e.getSource()).stop();
        });
        animTimer.start();
    }

    private int minSize(Component c) {
        Dimension min = c.getMinimumSize();
        return orientation == HORIZONTAL ? min.width : min.height;
    }

    private int clampLocation(int target, int total) {
        int minFirst = Math.max(80, minSize(first));
        int minSecond = Math.max(34, minSize(second));
        int max = Math.max(minFirst, total - GAP - minSecond);
        return Math.max(minFirst, Math.min(target, max));
    }

    private final class SplitLayout implements LayoutManager {
        @Override public void addLayoutComponent(String name, Component comp) { }
        @Override public void removeLayoutComponent(Component comp) { }
        @Override public Dimension preferredLayoutSize(Container parent) { return new Dimension(800, 600); }
        @Override public Dimension minimumLayoutSize(Container parent) { return new Dimension(200, 200); }

        @Override public void layoutContainer(Container parent) {
            int w = parent.getWidth();
            int h = parent.getHeight();
            if (w <= 0 || h <= 0) return;

            boolean firstVisible = first.isVisible();
            boolean secondVisible = second.isVisible();
            if (!firstVisible && !secondVisible) { handle.setVisible(false); return; }
            if (!firstVisible) { handle.setVisible(false); second.setBounds(0, 0, w, h); return; }
            if (!secondVisible) { handle.setVisible(false); first.setBounds(0, 0, w, h); return; }

            handle.setVisible(true);
            int total = orientation == HORIZONTAL ? w : h;
            if (lastTotal > 0 && lastTotal != total) {
                dividerLocation += (int) Math.round((total - lastTotal) * resizeWeight);
            }
            lastTotal = total;
            dividerLocation = clampLocation(dividerLocation, total);

            if (orientation == HORIZONTAL) {
                first.setBounds(0, 0, dividerLocation, h);
                handle.setBounds(dividerLocation, 0, GAP, h);
                int secondX = dividerLocation + GAP;
                second.setBounds(secondX, 0, Math.max(0, w - secondX), h);
            } else {
                first.setBounds(0, 0, w, dividerLocation);
                handle.setBounds(0, dividerLocation, w, GAP);
                int secondY = dividerLocation + GAP;
                second.setBounds(0, secondY, w, Math.max(0, h - secondY));
            }
        }
    }

    private final class DragHandle extends JComponent {
        private boolean hovered;
        private boolean dragging;
        private int dragOffset;

        DragHandle() {
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(orientation == HORIZONTAL ? Cursor.E_RESIZE_CURSOR : Cursor.N_RESIZE_CURSOR));
            MouseAdapter mouse = new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hovered = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hovered = false; repaint(); }
                @Override public void mousePressed(MouseEvent e) {
                    if (animTimer != null && animTimer.isRunning()) animTimer.stop();
                    dragging = true;
                    dragOffset = orientation == HORIZONTAL ? e.getX() : e.getY();
                    repaint();
                }
                @Override public void mouseReleased(MouseEvent e) { dragging = false; repaint(); }
                @Override public void mouseDragged(MouseEvent e) {
                    Point inParent = SwingUtilities.convertPoint(DragHandle.this, e.getPoint(), CustomSplitHandle.this);
                    int total = orientation == HORIZONTAL ? CustomSplitHandle.this.getWidth() : CustomSplitHandle.this.getHeight();
                    int pos = (orientation == HORIZONTAL ? inParent.x : inParent.y) - dragOffset;
                    dividerLocation = clampLocation(pos, total);
                    CustomSplitHandle.this.revalidate();
                    CustomSplitHandle.this.repaint();
                }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
        }

        @Override protected void paintComponent(Graphics graphics) {
            if (!hovered && !dragging) return;
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(0x3B, 0x82, 0xF6, dragging ? 235 : 185));
            if (orientation == HORIZONTAL) {
                int x = (getWidth() - 2) / 2;
                int inset = Math.min(18, getHeight() / 8);
                g.fillRoundRect(x, inset, 2, Math.max(8, getHeight() - inset * 2), 2, 2);
            } else {
                int y = (getHeight() - 2) / 2;
                int inset = Math.min(18, getWidth() / 8);
                g.fillRoundRect(inset, y, Math.max(8, getWidth() - inset * 2), 2, 2, 2);
            }
            g.dispose();
        }
    }
}
