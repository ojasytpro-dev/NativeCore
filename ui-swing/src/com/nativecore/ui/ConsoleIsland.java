package com.nativecore.ui;

import com.nativecore.ui.NativeCoreTheme.HoverFade;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.text.*;
import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.util.*;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Center-Bottom Floating Island: Metro Bundler, Device Logcat, and Inline PTY Terminal.
 * Collapses smoothly to a 34px pill bar when clicking the active tab or collapse chevron.
 */
public final class ConsoleIsland extends IslandCard {
    public static final int COLLAPSED_HEIGHT = 32;

    public enum Tab { METRO, LOGCAT, TERMINAL }

    private final Consumer<Tab> onTabActivated;
    private final Consumer<String> onTerminalInput;
    private final BiConsumer<Integer, Integer> onTerminalResize;
    private final Consumer<Boolean> onToggleCollapse;
    private final BiConsumer<String, Integer> onOpenFileLine;

    private final JPanel header = new JPanel(new BorderLayout());
    private final JPanel body = new JPanel(new CardLayout());
    private final Map<Tab, TabChip> tabChips = new EnumMap<>(Tab.class);
    private final JPanel logcatFilters = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2)) {
        @Override public Dimension getPreferredSize() {
            int w = Math.max(180, getParent() != null && getParent().getWidth() > 0 ? getParent().getWidth() : getWidth());
            if (w <= 0) w = 420;
            int x = 4;
            int rows = 1;
            for (Component c : getComponents()) {
                if (!c.isVisible()) continue;
                int cw = c.getPreferredSize().width + 4;
                if (x + cw > w && x > 4) {
                    rows++;
                    x = 4 + cw;
                } else {
                    x += cw;
                }
            }
            return new Dimension(w, rows * 26 + 4);
        }
    };
    private final JButton collapseBtn;

    private final LogView metroLog;
    private final LogView deviceLog;
    private final PtyTerminalView terminal;

    private final List<LogEntry> logcatEntries = new ArrayList<>();
    private final JTextField logcatSearch = new JTextField();
    private final JPanel metroToolbar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 2, 0));
    private boolean metroControlsConfigured;
    private String logcatLevel = "Verbose";
    private Tab activeTab = Tab.METRO;
    private boolean collapsed;
    private boolean autoStartSent;

    public ConsoleIsland(
        Consumer<Tab> onTabActivated,
        Consumer<String> onTerminalInput,
        BiConsumer<Integer, Integer> onTerminalResize,
        Consumer<Boolean> onToggleCollapse,
        BiConsumer<String, Integer> onOpenFileLine
    ) {
        super(new BorderLayout(0, 0));
        this.onTabActivated = onTabActivated;
        this.onTerminalInput = onTerminalInput;
        this.onTerminalResize = onTerminalResize;
        this.onToggleCollapse = onToggleCollapse;
        this.onOpenFileLine = onOpenFileLine;
        this.metroLog = new LogView(onOpenFileLine);
        this.deviceLog = new LogView(onOpenFileLine);
        this.terminal = new PtyTerminalView(onTerminalInput, onTerminalResize);

        header.setOpaque(false);
        header.setPreferredSize(new Dimension(1, NativeCoreTheme.uiInt("TabbedPane", "tabHeight")));
        header.setBorder(new EmptyBorder(0, 10, 0, 8));

        JPanel tabsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        tabsRow.setOpaque(false);
        tabsRow.add(makeTab(Tab.METRO, "Metro", "icons/package.svg"));
        tabsRow.add(makeTab(Tab.LOGCAT, "Logcat", "icons/stethoscope.svg"));
        tabsRow.add(makeTab(Tab.TERMINAL, "Terminal", "icons/terminal.svg"));
        header.add(tabsRow, BorderLayout.WEST);

        JPanel rightActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 4));
        rightActions.setOpaque(false);

        logcatFilters.setOpaque(false);
        ButtonGroup group = new ButtonGroup();
        for (String level : List.of("Verbose", "Debug", "Info", "Warn", "Error")) {
            JToggleButton filterBtn = createFilterPill(level, level.equals("Verbose"));
            group.add(filterBtn);
            logcatFilters.add(filterBtn);
        }
        logcatSearch.setPreferredSize(new Dimension(96, 22));
        logcatSearch.setFont(NativeCoreTheme.UI.deriveFont(11.5f));
        logcatSearch.setBackground(NativeCoreTheme.ELEVATED);
        logcatSearch.setForeground(NativeCoreTheme.TEXT);
        logcatSearch.setCaretColor(NativeCoreTheme.ACCENT);
        logcatSearch.setBorder(new EmptyBorder(2, 8, 2, 8));
        logcatSearch.putClientProperty("JTextField.placeholderText", "Filter logcat...");
        logcatSearch.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { rebuildLogcat(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { rebuildLogcat(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { rebuildLogcat(); }
        });
        logcatFilters.add(Box.createHorizontalStrut(4));
        logcatFilters.add(logcatSearch);
        logcatFilters.setVisible(false);


        metroToolbar.setOpaque(false);
        metroToolbar.setVisible(false);
        rightActions.add(metroToolbar);

        JButton clearBtn = NativeCoreTheme.iconButton(
            "icons/trash.svg", 14, "Clear Active Console",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, this::clearActive
        );
        rightActions.add(clearBtn);

        collapseBtn = NativeCoreTheme.iconButton(
            "icons/chevron-down.svg", 14, "Collapse / Expand Console (Alt+F12)",
            new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, () -> onToggleCollapse.accept(!collapsed)
        );
        rightActions.add(collapseBtn);

        header.add(rightActions, BorderLayout.EAST);

        JPanel metroWrap = wrapScroll(metroLog);
        JPanel logcatWrap = wrapScroll(deviceLog);
        logcatFilters.setBorder(new EmptyBorder(3, 0, 5, 0));
        logcatWrap.add(logcatFilters, BorderLayout.NORTH);

        body.setOpaque(false);
        body.setBorder(new EmptyBorder(2, 8, 6, 8));
        body.add(metroWrap, Tab.METRO.name());
        body.add(logcatWrap, Tab.LOGCAT.name());
        body.add(terminal, Tab.TERMINAL.name());

        add(header, BorderLayout.NORTH);
        add(body, BorderLayout.CENTER);

        metroLog.append("Metro Bundler ready — click Run or Metro to start bundling.\n", NativeCoreTheme.DIM);
        deviceLog.append("Device Logcat ready — connect a device to inspect runtime logs.\n", NativeCoreTheme.DIM);
        selectTab(Tab.METRO, false);
    }

    private TabChip makeTab(Tab tab, String label, String iconRes) {
        TabChip chip = new TabChip(label, iconRes, () -> {
            if (activeTab == tab) {
                onToggleCollapse.accept(!collapsed);
            } else {
                if (collapsed) onToggleCollapse.accept(false);
                selectTab(tab, true);
            }
        });
        tabChips.put(tab, chip);
        return chip;
    }

    private JPanel wrapScroll(JComponent comp) {
        JScrollPane scroll = new JScrollPane(comp);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.add(scroll, BorderLayout.CENTER);
        return p;
    }

    private JToggleButton createFilterPill(String label, boolean selected) {
        final float[] hover = {0f};
        JToggleButton btn = new JToggleButton(label, selected) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color bg = isSelected()
                    ? NativeCoreTheme.SELECTION_BG
                    : NativeCoreTheme.blend(new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, hover[0]);
                if (bg.getAlpha() > 0) {
                    g.setColor(bg);
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                }
                g.dispose();
                super.paintComponent(graphics);
            }
        };
        HoverFade anim = new HoverFade(btn, p -> hover[0] = p);
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
            @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
        });
        btn.setFont(NativeCoreTheme.UI.deriveFont(Font.PLAIN, 11.5f));
        btn.setForeground(selected ? NativeCoreTheme.SELECTION_FG : NativeCoreTheme.MUTED);
        btn.setFocusPainted(false);
        btn.setBorderPainted(false);
        btn.setContentAreaFilled(false);
        btn.setOpaque(false);
        btn.setBorder(new EmptyBorder(3, 8, 3, 8));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addChangeListener(e -> btn.setForeground(btn.isSelected() ? NativeCoreTheme.SELECTION_FG : NativeCoreTheme.MUTED));
        btn.addActionListener(e -> {
            logcatLevel = label;
            rebuildLogcat();
        });
        return btn;
    }

    public void setMetroControls(Runnable startMetro, Runnable stopMetro, Runnable reloadJs) {
        metroToolbar.removeAll();
        metroControlsConfigured = startMetro != null || stopMetro != null || reloadJs != null;
        if (startMetro != null) {
            metroToolbar.add(NativeCoreTheme.iconButton(
                "icons/play.svg", 13, "Start Metro Bundler",
                new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, startMetro
            ));
        }
        if (reloadJs != null) {
            metroToolbar.add(NativeCoreTheme.iconButton(
                "icons/refresh.svg", 13, "Reload JavaScript (R)",
                new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, reloadJs
            ));
        }
        if (stopMetro != null) {
            metroToolbar.add(NativeCoreTheme.iconButton(
                "icons/stop.svg", 12, "Stop Metro Bundler",
                new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, stopMetro
            ));
        }
        metroToolbar.setVisible(metroControlsConfigured && activeTab == Tab.METRO && !collapsed);
        metroToolbar.revalidate();
        metroToolbar.repaint();
    }

    public void selectTab(Tab tab) {
        selectTab(tab, true);
    }

    private void selectTab(Tab tab, boolean notify) {
        activeTab = tab;
        tabChips.forEach((t, chip) -> chip.setActive(t == tab));
        ((CardLayout) body.getLayout()).show(body, tab.name());
        logcatFilters.setVisible(tab == Tab.LOGCAT && !collapsed);
        metroToolbar.setVisible(metroControlsConfigured && tab == Tab.METRO && !collapsed);
        if (tab == Tab.TERMINAL && !collapsed) {
            SwingUtilities.invokeLater(terminal::requestFocusInWindow);
        }
        if (notify && onTabActivated != null) onTabActivated.accept(tab);
    }

    public Tab activeTab() {
        return activeTab;
    }

    public boolean isCollapsed() {
        return collapsed;
    }

    public void setCollapsed(boolean collapsed) {
        this.collapsed = collapsed;
        body.setVisible(!collapsed);
        logcatFilters.setVisible(!collapsed && activeTab == Tab.LOGCAT);
        metroToolbar.setVisible(!collapsed && metroControlsConfigured && activeTab == Tab.METRO);
        header.setPreferredSize(new Dimension(1, collapsed ? COLLAPSED_HEIGHT : NativeCoreTheme.uiInt("TabbedPane", "tabHeight")));
        collapseBtn.setIcon(NativeCoreTheme.svg(
            collapsed ? "icons/chevron-right.svg" : "icons/chevron-down.svg",
            14, NativeCoreTheme.ICON_DEFAULT
        ));
        revalidate();
        repaint();
    }

    public boolean markTerminalStarted() {
        if (autoStartSent) return false;
        autoStartSent = true;
        return true;
    }

    public int terminalColumns() {
        return terminal.columns();
    }

    public int terminalRows() {
        return terminal.rows();
    }

    public void appendMetro(String level, String line) {
        String badge = switch (normalizeLevel(level, line)) {
            case "error" -> "\u001b[91mERROR\u001b[0m ";
            case "warn" -> "\u001b[93mWARN \u001b[0m ";
            default -> "\u001b[96mINFO \u001b[0m ";
        };
        String bodyLine = line.endsWith("\n") ? line : line + "\n";
        metroLog.append(badge + bodyLine, colorForLevel(level, line));
    }

    public void appendLogcat(String level, String line) {
        String normalized = normalizeLevel(level, line);
        String text = line.endsWith("\n") ? line : line + "\n";
        logcatEntries.add(new LogEntry(normalized, text));
        if (logcatEntries.size() > 3500) {
            logcatEntries.remove(0);
        }
        if (matchesFilter(normalized, text)) {
            deviceLog.append(text, colorForLevel(normalized, text));
        }
    }

    public void appendTerminal(String chunk) {
        terminal.feed(chunk);
    }

    public void focusTerminal() {
        terminal.requestFocusInWindow();
    }

    private void rebuildLogcat() {
        deviceLog.clear();
        for (LogEntry entry : logcatEntries) {
            if (matchesFilter(entry.level, entry.text)) {
                deviceLog.append(entry.text, colorForLevel(entry.level, entry.text));
            }
        }
    }

    private boolean matchesFilter(String level, String text) {
        String query = logcatSearch.getText().trim().toLowerCase(Locale.ROOT);
        if (!query.isEmpty() && (text == null || !text.toLowerCase(Locale.ROOT).contains(query))) {
            return false;
        }
        return switch (logcatLevel) {
            case "Debug" -> !"verbose".equals(level);
            case "Info" -> "info".equals(level) || "warn".equals(level) || "error".equals(level);
            case "Warn" -> "warn".equals(level) || "error".equals(level);
            case "Error" -> "error".equals(level);
            default -> true;
        };
    }

    private void clearActive() {
        switch (activeTab) {
            case METRO -> metroLog.clear();
            case LOGCAT -> {
                logcatEntries.clear();
                deviceLog.clear();
            }
            case TERMINAL -> {
                terminal.clear();
                onTerminalInput.accept("\u000c");
            }
        }
    }

    private static String normalizeLevel(String level, String line) {
        String l = level == null ? "" : level.toLowerCase(Locale.ROOT);
        if (l.contains("err") || l.equals("e") || line.contains(" E ") || line.contains("ERROR") || line.contains("Exception")) return "error";
        if (l.contains("warn") || l.equals("w") || line.contains(" W ") || line.contains("WARN")) return "warn";
        if (l.contains("verb") || l.equals("v") || line.contains(" V ")) return "verbose";
        if (l.contains("deb") || l.equals("d") || line.contains(" D ")) return "debug";
        return "info";
    }

    private static Color colorForLevel(String level, String text) {
        String lower = level == null ? "" : level.toLowerCase(Locale.ROOT);
        if (lower.contains("err") || lower.equals("e")) return NativeCoreTheme.ROSE;
        if (lower.contains("warn") || lower.equals("w")) return NativeCoreTheme.AMBER;
        if (text != null && (text.contains("BUNDLE") || text.contains("Built") || text.contains("ready") || text.contains("✓"))) {
            return NativeCoreTheme.EMERALD;
        }
        return NativeCoreTheme.CODE_TEXT;
    }

    private record LogEntry(String level, String text) { }

    /** Clean underlined JetBrains-style console tab with #3B82F6 2px active bar (no boxed pill). */
    private static final class TabChip extends JPanel {
        private final JLabel title;
        private boolean active;
        private float hover;

        TabChip(String label, String iconRes, Runnable onClick) {
            super(new BorderLayout(6, 0));
            setOpaque(false);
            setBorder(new EmptyBorder(9, 8, 9, 8));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            JLabel icon = new JLabel(NativeCoreTheme.svg(iconRes, 13, NativeCoreTheme.ICON_DEFAULT));
            title = new JLabel(label);
            title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(12.2f));
            title.setForeground(NativeCoreTheme.MUTED);

            add(icon, BorderLayout.WEST);
            add(title, BorderLayout.CENTER);

            HoverFade anim = new HoverFade(this, p -> hover = p);
            MouseAdapter mouse = new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
                @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
                @Override public void mousePressed(MouseEvent e) {
                    if (SwingUtilities.isLeftMouseButton(e)) onClick.run();
                }
            };
            addMouseListener(mouse);
            title.addMouseListener(mouse);
            icon.addMouseListener(mouse);
        }

        void setActive(boolean active) {
            this.active = active;
            title.setForeground(active ? Color.WHITE : NativeCoreTheme.MUTED);
            repaint();
        }

        @Override protected void paintComponent(Graphics graphics) {
            IslandsTabPainter.paint(graphics, getWidth(), getHeight(), active,
                NativeCoreTheme.isWindowFocused(), hover > 0.01f);
        }
    }
    /** Crisp ANSI-aware monospace log pane with clickable file:line stack/bundle jumps. */
    private static final class LogView extends JTextPane {
        private static final java.util.regex.Pattern ANSI_SEQ = java.util.regex.Pattern.compile("\u001b\\[([0-9;]*)m");
        private static final java.util.regex.Pattern FILE_REF = java.util.regex.Pattern.compile(
            "([A-Za-z0-9_./\\\\-]+\\.(?:tsx|ts|jsx|js|json))(?::(\\d+))?"
        );
        private static final String ATTR_FILE = "nc-file";
        private static final String ATTR_LINE = "nc-line";

        LogView(BiConsumer<String, Integer> onOpenFileLine) {
            setEditable(false);
            setOpaque(false);
            setBackground(NativeCoreTheme.ISLAND);
            setForeground(NativeCoreTheme.CODE_TEXT);
            setFont(NativeCoreTheme.MONO.deriveFont(13.5f));
            setBorder(new EmptyBorder(4, 6, 4, 6));

            addMouseMotionListener(new MouseMotionAdapter() {
                @Override public void mouseMoved(MouseEvent e) {
                    int pos = viewToModel2D(e.getPoint());
                    boolean isLink = false;
                    if (pos >= 0 && pos < getStyledDocument().getLength()) {
                        AttributeSet attrs = getStyledDocument().getCharacterElement(pos).getAttributes();
                        isLink = attrs.getAttribute(ATTR_FILE) != null;
                    }
                    setCursor(Cursor.getPredefinedCursor(isLink ? Cursor.HAND_CURSOR : Cursor.TEXT_CURSOR));
                }
            });

            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (!SwingUtilities.isLeftMouseButton(e) || onOpenFileLine == null) return;
                    int pos = viewToModel2D(e.getPoint());
                    if (pos < 0 || pos >= getStyledDocument().getLength()) return;
                    AttributeSet attrs = getStyledDocument().getCharacterElement(pos).getAttributes();
                    Object f = attrs.getAttribute(ATTR_FILE);
                    if (f instanceof String path) {
                        int line = attrs.getAttribute(ATTR_LINE) instanceof Integer n ? n : 1;
                        onOpenFileLine.accept(path, line);
                    }
                }
            });
        }

        void clear() {
            setText("");
        }

        void append(String text, Color defaultFg) {
            StyledDocument doc = getStyledDocument();
            if (doc.getLength() > 200_000) {
                try { doc.remove(0, 80_000); } catch (BadLocationException ignored) { }
            }
            java.util.regex.Matcher ansi = ANSI_SEQ.matcher(text);
            int idx = 0;
            Color currentFg = defaultFg;
            while (ansi.find()) {
                if (ansi.start() > idx) {
                    insertSegment(doc, text.substring(idx, ansi.start()), currentFg);
                }
                currentFg = colorFromAnsi(ansi.group(1), defaultFg);
                idx = ansi.end();
            }
            if (idx < text.length()) {
                insertSegment(doc, text.substring(idx), currentFg);
            }
            setCaretPosition(doc.getLength());
        }

        private void insertSegment(StyledDocument doc, String seg, Color baseColor) {
            java.util.regex.Matcher ref = FILE_REF.matcher(seg);
            int pos = 0;
            while (ref.find()) {
                if (ref.start() > pos) {
                    insertStyled(doc, seg.substring(pos, ref.start()), baseColor, null, 1);
                }
                String path = ref.group(1).replace('\\', '/');
                if (path.startsWith("./")) path = path.substring(2);
                int line = 1;
                if (ref.group(2) != null) {
                    try { line = Math.max(1, Integer.parseInt(ref.group(2))); } catch (NumberFormatException ignored) { }
                }
                insertStyled(doc, ref.group(0), NativeCoreTheme.CYAN, path, line);
                pos = ref.end();
            }
            if (pos < seg.length()) {
                Color c = baseColor;
                if (seg.contains("BUNDLE") || seg.contains("Android Bundled")) c = NativeCoreTheme.EMERALD;
                insertStyled(doc, seg.substring(pos), c, null, 1);
            }
        }

        private static void insertStyled(StyledDocument doc, String text, Color fg, String linkPath, int line) {
            SimpleAttributeSet attrs = new SimpleAttributeSet();
            StyleConstants.setForeground(attrs, fg);
            if (linkPath != null) {
                StyleConstants.setUnderline(attrs, true);
                attrs.addAttribute(ATTR_FILE, linkPath);
                attrs.addAttribute(ATTR_LINE, line);
            }
            try { doc.insertString(doc.getLength(), text, attrs); } catch (BadLocationException ignored) { }
        }

        private static Color colorFromAnsi(String codes, Color fallback) {
            if (codes == null || codes.isEmpty() || codes.equals("0")) return fallback;
            for (String part : codes.split(";")) {
                switch (part) {
                    case "31", "91" -> { return NativeCoreTheme.ROSE; }
                    case "32", "92" -> { return NativeCoreTheme.EMERALD; }
                    case "33", "93" -> { return NativeCoreTheme.AMBER; }
                    case "34", "94" -> { return NativeCoreTheme.SELECTION_FG; }
                    case "36", "96" -> { return NativeCoreTheme.CYAN; }
                    case "90" -> { return NativeCoreTheme.DIM; }
                    case "0" -> { return fallback; }
                }
            }
            return fallback;
        }
    }

    /**
     * Inline native PTY terminal (no bottom input bar).
     * Processes ConPTY/VT100 CSI, SGR, and OSC sequences directly onto a character grid with scrollback,
     * renders a blinking #BCBEC4 block cursor, and streams raw keystrokes back to the PTY.
     */
    private static final class PtyTerminalView extends JComponent {
        private static final Color DEFAULT_FG = Color.decode("#D1D5DB");
        private static final int MAX_SCROLLBACK = 1200;

        private final Consumer<String> onInput;
        private final BiConsumer<Integer, Integer> onResize;

        private int cols = 100;
        private int rows = 14;
        private int charW = 8;
        private int lineH = 18;
        private int ascent = 14;

        private final List<Cell[]> scrollback = new ArrayList<>();
        private Cell[][] screen;
        private int curRow;
        private int curCol;
        private int scrollOffset;
        private boolean cursorVisible = true;
        private boolean blinkOn = true;

        private Color curFg = DEFAULT_FG;
        private Color curBg = null;
        private boolean curBold;

        // VT parser state
        private int vtState; // 0=text, 1=ESC, 2=CSI, 3=OSC, 4=OSC_ESC
        private final StringBuilder vtBuf = new StringBuilder();
        private final javax.swing.Timer resizeTimer;
        private int lastSentCols = -1;
        private int lastSentRows = -1;

        PtyTerminalView(Consumer<String> onInput, BiConsumer<Integer, Integer> onResize) {
            this.onInput = onInput;
            this.onResize = onResize;
            setFont(NativeCoreTheme.MONO.deriveFont(13.5f));
            setFocusable(true);
            setFocusTraversalKeysEnabled(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
            setBackground(NativeCoreTheme.ISLAND);

            screen = new Cell[rows][cols];
            clearScreenCells();

            javax.swing.Timer blink = new javax.swing.Timer(530, e -> {
                if (isFocusOwner()) {
                    blinkOn = !blinkOn;
                    repaint();
                } else if (!blinkOn) {
                    blinkOn = true;
                    repaint();
                }
            });
            blink.start();

            resizeTimer = new javax.swing.Timer(120, e -> syncSize());
            resizeTimer.setRepeats(false);

            addComponentListener(new ComponentAdapter() {
                @Override public void componentResized(ComponentEvent e) {
                    resizeTimer.restart();
                }
                @Override public void componentShown(ComponentEvent e) {
                    resizeTimer.restart();
                }
            });

            addMouseListener(new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    requestFocusInWindow();
                    if (SwingUtilities.isRightMouseButton(e)) {
                        showContextMenu(e.getX(), e.getY());
                    }
                }
            });

            addMouseWheelListener(e -> {
                int delta = e.getWheelRotation() * 3;
                scrollOffset = Math.max(0, Math.min(scrollback.size(), scrollOffset - delta));
                repaint();
            });

            addFocusListener(new FocusAdapter() {
                @Override public void focusGained(FocusEvent e) { blinkOn = true; repaint(); }
                @Override public void focusLost(FocusEvent e) { repaint(); }
            });

            addKeyListener(new KeyAdapter() {
                @Override public void keyPressed(KeyEvent e) {
                    String seq = mapControlKey(e);
                    if (seq != null) {
                        scrollOffset = 0;
                        onInput.accept(seq);
                        e.consume();
                    }
                }

                @Override public void keyTyped(KeyEvent e) {
                    char ch = e.getKeyChar();
                    if (ch == KeyEvent.CHAR_UNDEFINED || e.isControlDown() || e.isAltDown()) return;
                    if (ch >= 0x20 && ch != 0x7f) {
                        scrollOffset = 0;
                        onInput.accept(String.valueOf(ch));
                        e.consume();
                    }
                }
            });
        }

        private String mapControlKey(KeyEvent e) {
            if (e.isControlDown() && e.getKeyCode() == KeyEvent.VK_V) {
                pasteFromClipboard();
                return null;
            }
            if (e.isControlDown() && e.getKeyCode() >= KeyEvent.VK_A && e.getKeyCode() <= KeyEvent.VK_Z) {
                char ctrl = (char) (e.getKeyCode() - KeyEvent.VK_A + 1);
                return String.valueOf(ctrl);
            }
            return switch (e.getKeyCode()) {
                case KeyEvent.VK_ENTER -> "\r";
                case KeyEvent.VK_BACK_SPACE -> "\u007f";
                case KeyEvent.VK_TAB -> "\t";
                case KeyEvent.VK_ESCAPE -> "\u001b";
                case KeyEvent.VK_UP -> "\u001b[A";
                case KeyEvent.VK_DOWN -> "\u001b[B";
                case KeyEvent.VK_RIGHT -> "\u001b[C";
                case KeyEvent.VK_LEFT -> "\u001b[D";
                case KeyEvent.VK_HOME -> "\u001b[H";
                case KeyEvent.VK_END -> "\u001b[F";
                case KeyEvent.VK_DELETE -> "\u001b[3~";
                case KeyEvent.VK_PAGE_UP -> {
                    scrollOffset = Math.min(scrollback.size(), scrollOffset + Math.max(1, rows - 2));
                    repaint();
                    yield null;
                }
                case KeyEvent.VK_PAGE_DOWN -> {
                    scrollOffset = Math.max(0, scrollOffset - Math.max(1, rows - 2));
                    repaint();
                    yield null;
                }
                default -> null;
            };
        }

        private void showContextMenu(int x, int y) {
            JPopupMenu menu = new JPopupMenu();
            JMenuItem copyAll = new JMenuItem("Copy Visible Output");
            copyAll.addActionListener(e -> {
                StringBuilder sb = new StringBuilder();
                for (int r = 0; r < rows; r++) {
                    StringBuilder rowText = new StringBuilder();
                    for (int c = 0; c < cols; c++) rowText.append(screen[r][c].ch);
                    sb.append(rowText.toString().stripTrailing()).append('\n');
                }
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(sb.toString()), null);
            });
            JMenuItem paste = new JMenuItem("Paste");
            paste.addActionListener(e -> pasteFromClipboard());
            menu.add(copyAll);
            menu.add(paste);
            menu.show(this, x, y);
        }

        private void pasteFromClipboard() {
            try {
                Object data = Toolkit.getDefaultToolkit().getSystemClipboard().getData(DataFlavor.stringFlavor);
                if (data instanceof String s && !s.isEmpty()) {
                    onInput.accept(s);
                }
            } catch (Exception ignored) { }
        }

        int columns() { return cols; }
        int rows() { return rows; }

        void clear() {
            scrollback.clear();
            scrollOffset = 0;
            clearScreenCells();
            curRow = 0;
            curCol = 0;
            repaint();
        }

        private void syncSize() {
            FontMetrics fm = getFontMetrics(getFont());
            charW = Math.max(6, fm.charWidth('M'));
            lineH = Math.max(15, fm.getHeight() + 2);
            ascent = fm.getAscent();
            int w = Math.max(120, getWidth() - 12);
            int h = Math.max(60, getHeight() - 8);
            int newCols = Math.max(40, w / charW);
            int newRows = Math.max(4, h / lineH);
            if (newCols != cols || newRows != rows) {
                Cell[][] next = new Cell[newRows][newCols];
                for (int r = 0; r < newRows; r++) {
                    for (int c = 0; c < newCols; c++) {
                        next[r][c] = (r < rows && c < cols && screen[r][c] != null) ? screen[r][c] : Cell.blank();
                    }
                }
                screen = next;
                cols = newCols;
                rows = newRows;
                curRow = Math.min(curRow, rows - 1);
                curCol = Math.min(curCol, cols - 1);
                repaint();
            }
            if (newCols != lastSentCols || newRows != lastSentRows) {
                lastSentCols = newCols;
                lastSentRows = newRows;
                if (onResize != null) onResize.accept(newCols, newRows);
            }
        }

        void feed(String chunk) {
            if (chunk == null || chunk.isEmpty()) return;
            for (int i = 0; i < chunk.length(); i++) {
                char ch = chunk.charAt(i);
                switch (vtState) {
                    case 0 -> handleTextChar(ch);
                    case 1 -> { // ESC
                        if (ch == '[') {
                            vtState = 2;
                            vtBuf.setLength(0);
                        } else if (ch == ']') {
                            vtState = 3;
                            vtBuf.setLength(0);
                        } else if (ch == '(' || ch == ')' || ch == '*' || ch == '+') {
                            vtState = 5; // skip charset designation byte
                        } else {
                            vtState = 0;
                        }
                    }
                    case 2 -> { // CSI
                        if (ch >= '@' && ch <= '~') {
                            handleCsi(vtBuf.toString(), ch);
                            vtState = 0;
                        } else {
                            vtBuf.append(ch);
                        }
                    }
                    case 3 -> { // OSC
                        if (ch == '\u0007') {
                            vtState = 0;
                        } else if (ch == '\u001b') {
                            vtState = 4;
                        }
                    }
                    case 4 -> vtState = (ch == '\\') ? 0 : 3;
                    default -> vtState = 0;
                }
            }
            scrollOffset = 0;
            blinkOn = true;
            repaint();
        }

        private void handleTextChar(char ch) {
            switch (ch) {
                case '\u001b' -> vtState = 1;
                case '\r' -> curCol = 0;
                case '\n' -> lineFeed();
                case '\b' -> curCol = Math.max(0, curCol - 1);
                case '\t' -> {
                    int next = ((curCol / 4) + 1) * 4;
                    curCol = Math.min(cols - 1, next);
                }
                case '\u0007' -> { /* bell */ }
                default -> {
                    if (ch >= ' ') {
                        if (curCol >= cols) {
                            curCol = 0;
                            lineFeed();
                        }
                        screen[curRow][curCol] = new Cell(ch, curFg, curBg, curBold);
                        curCol++;
                    }
                }
            }
        }

        private void lineFeed() {
            if (curRow + 1 < rows) {
                curRow++;
            } else {
                scrollback.add(screen[0]);
                if (scrollback.size() > MAX_SCROLLBACK) scrollback.remove(0);
                for (int r = 0; r < rows - 1; r++) {
                    screen[r] = screen[r + 1];
                }
                screen[rows - 1] = new Cell[cols];
                for (int c = 0; c < cols; c++) screen[rows - 1][c] = Cell.blank();
            }
        }

        private void clearScreenCells() {
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < cols; c++) screen[r][c] = Cell.blank();
            }
        }

        private void handleCsi(String params, char cmd) {
            boolean decPrivate = params.startsWith("?");
            String clean = decPrivate ? params.substring(1) : params;
            String[] parts = clean.isEmpty() ? new String[0] : clean.split(";", -1);

            if (decPrivate) {
                if ((cmd == 'h' || cmd == 'l') && clean.equals("25")) {
                    cursorVisible = (cmd == 'h');
                }
                return;
            }

            switch (cmd) {
                case 'A' -> curRow = Math.max(0, curRow - param(parts, 0, 1));
                case 'B' -> curRow = Math.min(rows - 1, curRow + param(parts, 0, 1));
                case 'C' -> curCol = Math.min(cols - 1, curCol + param(parts, 0, 1));
                case 'D' -> curCol = Math.max(0, curCol - param(parts, 0, 1));
                case 'G' -> curCol = Math.max(0, Math.min(cols - 1, param(parts, 0, 1) - 1));
                case 'd' -> curRow = Math.max(0, Math.min(rows - 1, param(parts, 0, 1) - 1));
                case 'H', 'f' -> {
                    curRow = Math.max(0, Math.min(rows - 1, param(parts, 0, 1) - 1));
                    curCol = Math.max(0, Math.min(cols - 1, param(parts, 1, 1) - 1));
                }
                case 'K' -> {
                    int mode = param(parts, 0, 0);
                    int start = mode == 0 ? curCol : 0;
                    int end = mode == 1 ? Math.min(cols - 1, curCol) : cols - 1;
                    for (int c = Math.max(0, start); c <= end; c++) screen[curRow][c] = Cell.blank();
                }
                case 'J' -> {
                    int mode = param(parts, 0, 0);
                    if (mode == 2 || mode == 3) {
                        clearScreenCells();
                        curRow = 0;
                        curCol = 0;
                    } else if (mode == 0) {
                        for (int c = curCol; c < cols; c++) screen[curRow][c] = Cell.blank();
                        for (int r = curRow + 1; r < rows; r++) {
                            for (int c = 0; c < cols; c++) screen[r][c] = Cell.blank();
                        }
                    }
                }
                case 'X' -> {
                    int count = param(parts, 0, 1);
                    for (int c = curCol; c < Math.min(cols, curCol + count); c++) screen[curRow][c] = Cell.blank();
                }
                case 'm' -> applySgr(parts);
                default -> { }
            }
        }

        private void applySgr(String[] parts) {
            if (parts.length == 0) {
                curFg = DEFAULT_FG;
                curBg = null;
                curBold = false;
                return;
            }
            for (int i = 0; i < parts.length; i++) {
                int code = parseInt(parts[i], 0);
                if (code == 0) {
                    curFg = DEFAULT_FG;
                    curBg = null;
                    curBold = false;
                } else if (code == 1) {
                    curBold = true;
                } else if (code == 22) {
                    curBold = false;
                } else if (code == 39) {
                    curFg = DEFAULT_FG;
                } else if (code == 49) {
                    curBg = null;
                } else if (code >= 30 && code <= 37) {
                    curFg = ansiPalette(code - 30, curBold);
                } else if (code >= 90 && code <= 97) {
                    curFg = ansiPalette(code - 90, true);
                } else if (code >= 40 && code <= 47) {
                    curBg = ansiPalette(code - 40, false);
                } else if (code >= 100 && code <= 107) {
                    curBg = ansiPalette(code - 100, true);
                } else if ((code == 38 || code == 48) && i + 1 < parts.length) {
                    int mode = parseInt(parts[i + 1], -1);
                    if (mode == 2 && i + 4 < parts.length) {
                        Color rgb = new Color(
                            clampByte(parseInt(parts[i + 2], 200)),
                            clampByte(parseInt(parts[i + 3], 200)),
                            clampByte(parseInt(parts[i + 4], 200))
                        );
                        if (code == 38) curFg = rgb; else curBg = rgb;
                        i += 4;
                    } else if (mode == 5 && i + 2 < parts.length) {
                        Color idx = ansi256(parseInt(parts[i + 2], 7));
                        if (code == 38) curFg = idx; else curBg = idx;
                        i += 2;
                    }
                }
            }
        }

        private static int clampByte(int v) { return Math.max(0, Math.min(255, v)); }

        private static int param(String[] parts, int idx, int def) {
            if (idx >= parts.length || parts[idx].isEmpty()) return def;
            return parseInt(parts[idx], def);
        }

        private static int parseInt(String s, int def) {
            try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return def; }
        }

        private static Color ansiPalette(int idx, boolean bright) {
            return switch (idx) {
                case 0 -> bright ? Color.decode("#9CA3AF") : Color.decode("#6B7280");
                case 1 -> bright ? Color.decode("#F87171") : Color.decode("#E06C75");
                case 2 -> bright ? Color.decode("#34D399") : Color.decode("#10B981");
                case 3 -> bright ? Color.decode("#FBBF24") : Color.decode("#E5C07B");
                case 4 -> bright ? Color.decode("#38BDF8") : Color.decode("#60A5FA");
                case 5 -> bright ? Color.decode("#A78BFA") : Color.decode("#C084FC");
                case 6 -> bright ? Color.decode("#38BDF8") : Color.decode("#22D3EE");
                default -> bright ? Color.WHITE : DEFAULT_FG;
            };
        }

        private static Color ansi256(int n) {
            if (n < 16) return ansiPalette(n % 8, n >= 8);
            if (n >= 232) {
                int v = 8 + (n - 232) * 10;
                return new Color(v, v, v);
            }
            int k = n - 16;
            int r = (k / 36) * 51;
            int g = ((k / 6) % 6) * 51;
            int b = (k % 6) * 51;
            return new Color(r, g, b);
        }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setFont(getFont());
            if (charW <= 0) syncSize();

            int startLine = Math.max(0, scrollback.size() - scrollOffset);
            int padX = 8;
            int padY = 4;

            for (int r = 0; r < rows; r++) {
                int srcIdx = startLine + r;
                Cell[] rowCells = srcIdx < scrollback.size()
                    ? scrollback.get(srcIdx)
                    : screen[Math.min(rows - 1, srcIdx - scrollback.size())];
                int y = padY + r * lineH;
                for (int c = 0; c < Math.min(cols, rowCells.length); c++) {
                    Cell cell = rowCells[c];
                    int x = padX + c * charW;
                    if (cell.bg != null) {
                        g.setColor(cell.bg);
                        g.fillRect(x, y, charW, lineH);
                    }
                    if (cell.ch != ' ') {
                        g.setColor(cell.fg);
                        g.drawString(String.valueOf(cell.ch), x, y + ascent);
                    }
                }
            }

            if (scrollOffset == 0 && cursorVisible && (blinkOn || !isFocusOwner())) {
                int cx = padX + Math.min(cols - 1, curCol) * charW;
                int cy = padY + Math.min(rows - 1, curRow) * lineH;
                if (isFocusOwner()) {
                    g.setColor(DEFAULT_FG);
                    g.fillRect(cx, cy + 2, charW, lineH - 4);
                    char ch = screen[curRow][Math.min(cols - 1, curCol)].ch;
                    if (ch != ' ') {
                        g.setColor(NativeCoreTheme.ISLAND);
                        g.drawString(String.valueOf(ch), cx, cy + ascent);
                    }
                } else {
                    g.setColor(new Color(0xBC, 0xBE, 0xC4, 110));
                    g.drawRect(cx, cy + 2, charW - 1, lineH - 5);
                }
            }
            g.dispose();
        }

        private record Cell(char ch, Color fg, Color bg, boolean bold) {
            static Cell blank() { return new Cell(' ', DEFAULT_FG, null, false); }
        }
    }
}
