package com.nativecore.ui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.RoundRectangle2D;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.function.Consumer;

/**
 * Centered floating Command Palette & Fuzzy File Finder (Ctrl+K / Double Shift / Ctrl+Shift+A).
 */
public final class CommandPaletteDialog extends JDialog {
    public record PaletteAction(String title, String category, String shortcut, Runnable run) { }

    public enum Scope { ALL, FILES, ACTIONS }

    private record Entry(boolean isAction, String title, String detail, String shortcut, String relPath, Runnable action, int score) { }

    private static final Color CARD_BG = NativeCoreTheme.ISLAND;
    private static final Color CARD_BORDER = NativeCoreTheme.ISLAND_BORDER;
    private static final Set<String> IGNORED_DIRS = Set.of(
        ".git", "node_modules", "build", "target", ".gradle", ".expo", "dist", ".idea"
    );

    private final Path workspace;
    private final List<PaletteAction> actions;
    private final Consumer<String> openFile;

    private final JTextField searchField = new JTextField();
    private final DefaultListModel<Entry> model = new DefaultListModel<>();
    private final JList<Entry> list = new JList<>(model);
    private final List<String> cachedFiles = new ArrayList<>();
    private final Map<Scope, JToggleButton> scopeButtons = new EnumMap<>(Scope.class);
    private Scope activeScope;

    public static void open(
        Frame owner,
        Path workspace,
        Scope initialScope,
        List<PaletteAction> actions,
        Consumer<String> openFile
    ) {
        CommandPaletteDialog dlg = new CommandPaletteDialog(owner, workspace, initialScope, actions, openFile);
        dlg.setVisible(true);
    }

    private CommandPaletteDialog(
        Frame owner,
        Path workspace,
        Scope initialScope,
        List<PaletteAction> actions,
        Consumer<String> openFile
    ) {
        super(owner, false);
        this.workspace = workspace;
        this.actions = actions == null ? List.of() : actions;
        this.openFile = openFile;
        this.activeScope = initialScope == null ? Scope.ALL : initialScope;

        setUndecorated(true);
        setBackground(new Color(0, 0, 0, 0));

        JPanel root = new JPanel(new BorderLayout(0, 6)) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 24, 24);
                g.setColor(CARD_BG);
                g.fill(shape);
                g.setColor(CARD_BORDER);
                g.setStroke(new BasicStroke(1f));
                g.draw(shape);
                g.dispose();
            }
        };
        root.setOpaque(false);
        root.setBorder(new EmptyBorder(12, 14, 12, 14));

        // Header: Scope pills + Esc hint
        JPanel topRow = new JPanel(new BorderLayout());
        topRow.setOpaque(false);

        JPanel scopeBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        scopeBar.setOpaque(false);
        ButtonGroup group = new ButtonGroup();
        for (Scope s : Scope.values()) {
            String name = switch (s) {
                case ALL -> "All";
                case FILES -> "Files";
                case ACTIONS -> "Actions";
            };
            JToggleButton btn = createScopeButton(name, s == activeScope, () -> {
                activeScope = s;
                refresh();
            });
            group.add(btn);
            scopeButtons.put(s, btn);
            scopeBar.add(btn);
        }
        topRow.add(scopeBar, BorderLayout.WEST);

        JLabel escHint = new JLabel("Esc to close");
        escHint.setFont(NativeCoreTheme.UI.deriveFont(11f));
        escHint.setForeground(NativeCoreTheme.DIM);
        topRow.add(escHint, BorderLayout.EAST);

        // Search input row
        JPanel inputRow = new JPanel(new BorderLayout(8, 0)) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(NativeCoreTheme.ISLAND);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 16, 16);
                g.setColor(NativeCoreTheme.ELEVATED_HOVER);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 16, 16);
                g.dispose();
            }
        };
        inputRow.setOpaque(false);
        inputRow.setBorder(new EmptyBorder(7, 10, 7, 10));

        JLabel searchIcon = new JLabel(NativeCoreTheme.svg("icons/search.svg", 15, NativeCoreTheme.ACCENT));
        searchField.setBorder(BorderFactory.createEmptyBorder());
        searchField.setOpaque(false);
        searchField.setFont(NativeCoreTheme.UI.deriveFont(13.5f));
        searchField.setForeground(NativeCoreTheme.TEXT);
        searchField.setCaretColor(NativeCoreTheme.ACCENT);
        searchField.putClientProperty("JTextField.placeholderText", "Search files, symbols, or NativeCore actions...");

        inputRow.add(searchIcon, BorderLayout.WEST);
        inputRow.add(searchField, BorderLayout.CENTER);

        JPanel north = new JPanel(new BorderLayout(0, 8));
        north.setOpaque(false);
        north.add(topRow, BorderLayout.NORTH);
        north.add(inputRow, BorderLayout.CENTER);
        root.add(north, BorderLayout.NORTH);

        // Results list
        list.setOpaque(false);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setFixedCellHeight(36);
        list.setCellRenderer(new EntryRenderer());

        JScrollPane scroll = new JScrollPane(list);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        root.add(scroll, BorderLayout.CENTER);

        setContentPane(root);
        setSize(580, 420);
        if (owner != null) {
            Point loc = owner.getLocationOnScreen();
            setLocation(loc.x + (owner.getWidth() - getWidth()) / 2, loc.y + Math.max(58, owner.getHeight() / 7));
        } else {
            setLocationRelativeTo(null);
        }

        indexFiles();
        refresh();

        searchField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { refresh(); }
            @Override public void removeUpdate(DocumentEvent e) { refresh(); }
            @Override public void changedUpdate(DocumentEvent e) { refresh(); }
        });

        searchField.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    dispose();
                } else if (e.getKeyCode() == KeyEvent.VK_DOWN) {
                    moveSelection(1);
                    e.consume();
                } else if (e.getKeyCode() == KeyEvent.VK_UP) {
                    moveSelection(-1);
                    e.consume();
                } else if (e.getKeyCode() == KeyEvent.VK_ENTER) {
                    executeSelected();
                    e.consume();
                } else if (e.getKeyCode() == KeyEvent.VK_TAB) {
                    cycleScope();
                    e.consume();
                }
            }
        });

        list.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int idx = list.locationToIndex(e.getPoint());
                if (idx >= 0) {
                    list.setSelectedIndex(idx);
                    executeSelected();
                }
            }
        });

        addWindowFocusListener(new WindowFocusListener() {
            @Override public void windowGainedFocus(WindowEvent e) { SwingUtilities.invokeLater(searchField::requestFocusInWindow); }
            @Override public void windowLostFocus(WindowEvent e) { dispose(); }
        });
    }

    private JToggleButton createScopeButton(String label, boolean selected, Runnable onSelect) {
        JToggleButton btn = new JToggleButton(label, selected) {
            @Override protected void paintComponent(Graphics graphics) {
                if (isSelected()) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(NativeCoreTheme.SELECTION_BG);
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                    g.dispose();
                }
                super.paintComponent(graphics);
            }
        };
        btn.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(11.5f));
        btn.setForeground(selected ? NativeCoreTheme.SELECTION_FG : NativeCoreTheme.MUTED);
        btn.setFocusPainted(false);
        btn.setBorderPainted(false);
        btn.setContentAreaFilled(false);
        btn.setOpaque(false);
        btn.setBorder(new EmptyBorder(4, 10, 4, 10));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addChangeListener(e -> btn.setForeground(btn.isSelected() ? NativeCoreTheme.SELECTION_FG : NativeCoreTheme.MUTED));
        btn.addActionListener(e -> onSelect.run());
        return btn;
    }

    private void cycleScope() {
        Scope[] vals = Scope.values();
        activeScope = vals[(activeScope.ordinal() + 1) % vals.length];
        JToggleButton btn = scopeButtons.get(activeScope);
        if (btn != null) btn.setSelected(true);
        refresh();
    }

    private void indexFiles() {
        if (workspace == null || !Files.isDirectory(workspace)) return;
        try (var stream = Files.walk(workspace, 8)) {
            stream.filter(Files::isRegularFile).forEach(p -> {
                if (cachedFiles.size() >= 1500) return;
                Path rel = workspace.relativize(p);
                for (Path part : rel) {
                    if (IGNORED_DIRS.contains(part.toString())) return;
                }
                cachedFiles.add(rel.toString().replace('\\', '/'));
            });
        } catch (Exception ignored) { }
    }

    private void refresh() {
        String q = searchField.getText().trim().toLowerCase(Locale.ROOT);
        List<Entry> results = new ArrayList<>();

        if (activeScope != Scope.FILES) {
            for (PaletteAction a : actions) {
                int score = fuzzyScore(q, a.title() + " " + a.category());
                if (q.isEmpty() || score > 0) {
                    results.add(new Entry(true, a.title(), a.category(), a.shortcut(), null, a.run(), score + 10));
                }
            }
        }

        if (activeScope != Scope.ACTIONS) {
            for (String rel : cachedFiles) {
                String name = rel.contains("/") ? rel.substring(rel.lastIndexOf('/') + 1) : rel;
                int nameScore = fuzzyScore(q, name);
                int pathScore = fuzzyScore(q, rel);
                int score = Math.max(nameScore * 2, pathScore);
                if (q.isEmpty() || score > 0) {
                    String folder = rel.contains("/") ? rel.substring(0, rel.lastIndexOf('/')) : "";
                    results.add(new Entry(false, name, folder, "", rel, null, score));
                }
            }
        }

        results.sort(Comparator.comparingInt(Entry::score).reversed().thenComparing(Entry::title));
        model.clear();
        int limit = Math.min(60, results.size());
        for (int i = 0; i < limit; i++) model.addElement(results.get(i));
        if (!model.isEmpty()) list.setSelectedIndex(0);
    }

    private static int fuzzyScore(String query, String target) {
        if (query.isEmpty()) return 1;
        String lower = target.toLowerCase(Locale.ROOT);
        if (lower.equals(query)) return 200;
        if (lower.startsWith(query)) return 140;
        int idx = lower.indexOf(query);
        if (idx >= 0) return 90 - Math.min(40, idx);

        int qi = 0;
        int consec = 0;
        int score = 0;
        for (int i = 0; i < lower.length() && qi < query.length(); i++) {
            if (lower.charAt(i) == query.charAt(qi)) {
                qi++;
                consec++;
                score += 4 + consec * 2;
            } else {
                consec = 0;
            }
        }
        return qi == query.length() ? score : 0;
    }

    private void moveSelection(int delta) {
        if (model.isEmpty()) return;
        int idx = list.getSelectedIndex();
        if (idx < 0) idx = 0;
        else idx = Math.max(0, Math.min(model.size() - 1, idx + delta));
        list.setSelectedIndex(idx);
        list.ensureIndexIsVisible(idx);
    }

    private void executeSelected() {
        Entry e = list.getSelectedValue();
        if (e == null) return;
        dispose();
        if (e.isAction && e.action != null) {
            SwingUtilities.invokeLater(e.action);
        } else if (e.relPath != null) {
            SwingUtilities.invokeLater(() -> openFile.accept(e.relPath));
        }
    }

    private static final class EntryRenderer implements ListCellRenderer<Entry> {
        @Override
        public Component getListCellRendererComponent(JList<? extends Entry> list, Entry value, int index, boolean isSelected, boolean cellHasFocus) {
            JPanel row = new JPanel(new BorderLayout(10, 0)) {
                @Override protected void paintComponent(Graphics graphics) {
                    if (isSelected) {
                        Graphics2D g = (Graphics2D) graphics.create();
                        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        g.setColor(NativeCoreTheme.SELECTION_BG);
                        g.fillRoundRect(0, 1, getWidth(), getHeight() - 2, 12, 12);
                        g.dispose();
                    }
                }
            };
            row.setOpaque(false);
            row.setBorder(new EmptyBorder(4, 10, 4, 10));

            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
            left.setOpaque(false);
            Icon icon = value.isAction
                ? NativeCoreTheme.svg("icons/play.svg", 13, isSelected ? NativeCoreTheme.SELECTION_FG : NativeCoreTheme.ACCENT)
                : NativeCoreTheme.fileIcon(value.title, false, false);
            JLabel iconLbl = new JLabel(icon);
            JLabel title = new JLabel(value.title);
            title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(12.5f));
            title.setForeground(isSelected ? NativeCoreTheme.TEXT : NativeCoreTheme.CODE_TEXT);

            JLabel detail = new JLabel(value.detail);
            detail.setFont(NativeCoreTheme.UI.deriveFont(11.5f));
            detail.setForeground(NativeCoreTheme.DIM);

            left.add(iconLbl);
            left.add(title);
            if (!value.detail.isEmpty()) left.add(detail);
            row.add(left, BorderLayout.CENTER);

            if (value.shortcut != null && !value.shortcut.isEmpty()) {
                JLabel sc = new JLabel(value.shortcut);
                sc.setFont(NativeCoreTheme.MONO.deriveFont(11f));
                sc.setForeground(NativeCoreTheme.MUTED);
                row.add(sc, BorderLayout.EAST);
            }
            return row;
        }
    }
}
