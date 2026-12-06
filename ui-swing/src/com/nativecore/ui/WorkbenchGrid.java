package com.nativecore.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** Owns the three workspace columns and the editor/console row in one layout. */
final class WorkbenchGrid extends JPanel {
    private static final int GAP = NativeCoreTheme.ISLAND_GAP;
    private final ExplorerIsland explorer;
    private final EditorIsland editor;
    private final ConsoleIsland console;
    private final DeviceStageIsland device;
    private final JComponent leftHandle = handle(Cursor.E_RESIZE_CURSOR, Side.LEFT);
    private final JComponent rightHandle = handle(Cursor.E_RESIZE_CURSOR, Side.RIGHT);
    private final JComponent consoleHandle = handle(Cursor.N_RESIZE_CURSOR, Side.CONSOLE);
    private int leftWidth = 244;
    private int rightWidth = 336;
    private int consoleHeight = 210;

    private enum Side { LEFT, RIGHT, CONSOLE }

    WorkbenchGrid(ExplorerIsland explorer, EditorIsland editor, ConsoleIsland console, DeviceStageIsland device) {
        super(null);
        this.explorer = explorer;
        this.editor = editor;
        this.console = console;
        this.device = device;
        setOpaque(false);
        add(explorer); add(editor); add(console); add(device);
        add(leftHandle); add(rightHandle); add(consoleHandle);
    }

    void setExplorerVisible(boolean visible) { explorer.setVisible(visible); revalidate(); repaint(); }
    void setDeviceVisible(boolean visible) { device.setVisible(visible); revalidate(); repaint(); }
    void setConsoleVisible(boolean visible) { console.setVisible(visible); revalidate(); repaint(); }

    @Override public void doLayout() {
        int w = getWidth(), h = getHeight();
        boolean showLeft = explorer.isVisible(), showRight = device.isVisible();
        int available = Math.max(0, w - (showLeft ? GAP : 0) - (showRight ? GAP : 0));
        int left = showLeft ? Math.min(leftWidth, Math.max(160, available / 5)) : 0;
        int right = showRight ? Math.min(rightWidth, Math.max(240, available - left - 380)) : 0;
        if (left + right > available - 220) {
            double scale = Math.max(0, available - 220) / (double) Math.max(1, left + right);
            left = (int) (left * scale);
            right = (int) (right * scale);
        }
        int centerX = left + (showLeft ? GAP : 0);
        int centerW = Math.max(0, available - left - right);
        int rightX = centerX + centerW + (showRight ? GAP : 0);
        boolean showConsole = console.isVisible();
        int bottom = showConsole ? (console.isCollapsed() ? ConsoleIsland.COLLAPSED_HEIGHT : Math.min(consoleHeight, Math.max(100, h - GAP - 240))) : 0;
        int editorH = Math.max(0, h - (showConsole ? GAP : 0) - bottom);

        explorer.setBounds(0, 0, left, h);
        leftHandle.setBounds(left, 0, showLeft ? GAP : 0, h);
        editor.setBounds(centerX, 0, centerW, editorH);
        consoleHandle.setBounds(centerX, editorH, centerW, GAP);
        console.setBounds(centerX, editorH + (showConsole ? GAP : 0), centerW, bottom);
        rightHandle.setBounds(centerX + centerW, 0, showRight ? GAP : 0, h);
        device.setBounds(rightX, 0, right, h);
        leftHandle.setVisible(showLeft);
        rightHandle.setVisible(showRight);
        consoleHandle.setVisible(showConsole);
    }

    private JComponent handle(int cursor, Side side) {
        JComponent grip = new JComponent() {
            private boolean hovered;
            @Override protected void paintComponent(Graphics g) {
                if (!hovered) return;
                g.setColor(NativeCoreTheme.ACCENT);
                if (side == Side.CONSOLE) g.fillRect(0, (getHeight() - 1) / 2, getWidth(), 1);
                else g.fillRect((getWidth() - 1) / 2, 0, 1, getHeight());
            }
            @Override protected void processMouseEvent(MouseEvent e) {
                if (e.getID() == MouseEvent.MOUSE_ENTERED) hovered = true;
                if (e.getID() == MouseEvent.MOUSE_EXITED) hovered = false;
                super.processMouseEvent(e);
                repaint();
            }
        };
        grip.setCursor(Cursor.getPredefinedCursor(cursor));
        MouseAdapter drag = new MouseAdapter() {
            private Point anchor;
            private int original;
            @Override public void mouseEntered(MouseEvent e) { grip.repaint(); }
            @Override public void mousePressed(MouseEvent e) {
                anchor = SwingUtilities.convertPoint(grip, e.getPoint(), WorkbenchGrid.this);
                original = switch (side) { case LEFT -> leftWidth; case RIGHT -> rightWidth; case CONSOLE -> consoleHeight; };
            }
            @Override public void mouseDragged(MouseEvent e) {
                if (anchor == null) return;
                Point current = SwingUtilities.convertPoint(grip, e.getPoint(), WorkbenchGrid.this);
                switch (side) {
                    case LEFT -> leftWidth = Math.clamp(original + current.x - anchor.x, 180, 360);
                    case RIGHT -> rightWidth = Math.clamp(original - current.x + anchor.x, 270, 420);
                    case CONSOLE -> consoleHeight = Math.clamp(original - current.y + anchor.y, 120, 420);
                }
                revalidate(); repaint();
            }
            @Override public void mouseReleased(MouseEvent e) { anchor = null; }
        };
        grip.addMouseListener(drag); grip.addMouseMotionListener(drag);
        return grip;
    }
}
