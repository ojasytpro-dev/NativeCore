package com.nativecore.ui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.RoundRectangle2D;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** NativeCore non-blocking toasts, notification center, dark dialogs, settings, shortcuts, and folder picker. */
public final class Overlays {
    public record EditorPrefs(int fontSize, int tabSize, boolean indentGuides, boolean wordWrap, boolean lineNumbers) { }

    private static final List<String> NOTIFICATIONS = new ArrayList<>();

    private Overlays() { }

    public static void toast(JFrame frame, String message, boolean isError) {
        if (message != null && !message.isBlank()) {
            NOTIFICATIONS.add(message);
            if (NOTIFICATIONS.size() > 30) NOTIFICATIONS.removeFirst();
        }
        if (frame == null || !frame.isShowing()) return;
        JLayeredPane layered = frame.getLayeredPane();
        for (Component c : layered.getComponentsInLayer(JLayeredPane.POPUP_LAYER)) {
            if ("nc-toast".equals(c.getName())) layered.remove(c);
        }

        JPanel toast = new JPanel(new BorderLayout(10, 0)) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(NativeCoreTheme.ELEVATED);
                g.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 20, 20));
                g.setColor(NativeCoreTheme.ELEVATED_ACTIVE);
                g.setStroke(new BasicStroke(1f));
                g.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 20, 20));
                g.dispose();
            }
        };
        toast.setName("nc-toast");
        toast.setOpaque(false);
        toast.setBorder(new EmptyBorder(9, 13, 9, 14));
        toast.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        JComponent dot = new JComponent() {
            { setPreferredSize(new Dimension(8, 8)); }
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(isError ? NativeCoreTheme.ROSE : NativeCoreTheme.EMERALD);
                g.fillOval(0, (getHeight() - 8) / 2, 8, 8);
                g.dispose();
            }
        };
        toast.add(dot, BorderLayout.WEST);

        JLabel label = new JLabel(message);
        label.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
        label.setForeground(NativeCoreTheme.TEXT);
        toast.add(label, BorderLayout.CENTER);

        Dimension pref = toast.getPreferredSize();
        int w = Math.min(440, Math.max(180, pref.width));
        int h = Math.max(36, pref.height);
        toast.setBounds(Math.max(16, layered.getWidth() - w - 54), Math.max(50, layered.getHeight() - h - 36), w, h);

        layered.add(toast, JLayeredPane.POPUP_LAYER);
        layered.revalidate();
        layered.repaint();

        Timer timer = new Timer(isError ? 4500 : 2800, e -> {
            layered.remove(toast);
            layered.revalidate();
            layered.repaint();
        });
        timer.setRepeats(false);
        timer.start();
        toast.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                timer.stop();
                layered.remove(toast);
                layered.revalidate();
                layered.repaint();
            }
        });
    }

    public static void showNotifications(Component anchor) {
        JPopupMenu popup = new JPopupMenu();
        if (NOTIFICATIONS.isEmpty()) {
            JMenuItem none = new JMenuItem("No recent notifications");
            none.setEnabled(false);
            popup.add(none);
        } else {
            for (int i = NOTIFICATIONS.size() - 1; i >= Math.max(0, NOTIFICATIONS.size() - 10); i--) {
                JMenuItem item = new JMenuItem(NOTIFICATIONS.get(i));
                item.setEnabled(false);
                popup.add(item);
            }
            popup.addSeparator();
            JMenuItem clear = new JMenuItem("Clear Notifications");
            clear.addActionListener(e -> NOTIFICATIONS.clear());
            popup.add(clear);
        }
        popup.show(anchor, -160, anchor.getHeight() + 6);
    }

    public static String prompt(Component parent, String title, String subtitle, String initialValue) {
        Window owner = parent instanceof Window w ? w : SwingUtilities.getWindowAncestor(parent);
        final String[] result = {null};
        JDialog dialog = createCardDialog(owner, 420, 178);
        JPanel card = (JPanel) dialog.getContentPane();

        JLabel titleLbl = new JLabel(title);
        titleLbl.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(13.5f));
        titleLbl.setForeground(NativeCoreTheme.TEXT);

        JLabel subLbl = new JLabel(subtitle);
        subLbl.setFont(NativeCoreTheme.UI.deriveFont(12f));
        subLbl.setForeground(NativeCoreTheme.MUTED);

        JTextField input = new JTextField(initialValue == null ? "" : initialValue);
        input.setFont(NativeCoreTheme.UI);
        input.setBackground(NativeCoreTheme.ISLAND);
        input.setForeground(NativeCoreTheme.TEXT);
        input.setCaretColor(NativeCoreTheme.ACCENT);
        input.setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
        input.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(NativeCoreTheme.ELEVATED_ACTIVE, 1, true),
            new EmptyBorder(6, 10, 6, 10)
        ));
        if (initialValue != null && !initialValue.isEmpty()) input.selectAll();

        JPanel center = new JPanel();
        center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));
        center.setOpaque(false);
        titleLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        subLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        input.setAlignmentX(Component.LEFT_ALIGNMENT);
        center.add(titleLbl);
        center.add(Box.createVerticalStrut(6));
        center.add(subLbl);
        center.add(Box.createVerticalStrut(10));
        center.add(input);
        card.add(center, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        footer.setOpaque(false);
        JButton cancel = NativeCoreTheme.pillButton("Cancel", null, NativeCoreTheme.CANVAS, NativeCoreTheme.ELEVATED_HOVER, NativeCoreTheme.TEXT, NativeCoreTheme.UI, dialog::dispose);
        Runnable submit = () -> { result[0] = input.getText(); dialog.dispose(); };
        JButton ok = NativeCoreTheme.pillButton("Confirm", null, NativeCoreTheme.ACCENT, NativeCoreTheme.ACCENT_HOVER, Color.WHITE, NativeCoreTheme.UI_SEMIBOLD, submit);
        footer.add(cancel);
        footer.add(ok);
        card.add(footer, BorderLayout.SOUTH);

        input.addActionListener(e -> submit.run());
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        SwingUtilities.invokeLater(input::requestFocusInWindow);
        dialog.setVisible(true);
        return result[0];
    }

    public static boolean confirm(Component parent, String title, String message, String confirmLabel, boolean danger) {
        Window owner = parent instanceof Window w ? w : SwingUtilities.getWindowAncestor(parent);
        final boolean[] accepted = {false};
        JDialog dialog = createCardDialog(owner, 420, 158);
        JPanel card = (JPanel) dialog.getContentPane();

        JPanel center = new JPanel();
        center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));
        center.setOpaque(false);

        JLabel titleLbl = new JLabel(title);
        titleLbl.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(13.5f));
        titleLbl.setForeground(NativeCoreTheme.TEXT);
        titleLbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        String safe = message.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        JLabel msgLbl = new JLabel("<html><body style='width:360px'>" + safe + "</body></html>");
        msgLbl.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
        msgLbl.setForeground(NativeCoreTheme.MUTED);
        msgLbl.setAlignmentX(Component.LEFT_ALIGNMENT);

        center.add(titleLbl);
        center.add(Box.createVerticalStrut(8));
        center.add(msgLbl);
        card.add(center, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        footer.setOpaque(false);
        JButton cancel = NativeCoreTheme.pillButton("Cancel", null, NativeCoreTheme.CANVAS, NativeCoreTheme.ELEVATED_HOVER, NativeCoreTheme.TEXT, NativeCoreTheme.UI, dialog::dispose);
        Color bg = danger ? NativeCoreTheme.ROSE : NativeCoreTheme.ACCENT;
        Color hover = danger ? Color.decode("#DC2626") : NativeCoreTheme.ACCENT_HOVER;
        JButton ok = NativeCoreTheme.pillButton(confirmLabel, null, bg, hover, Color.WHITE, NativeCoreTheme.UI_SEMIBOLD, () -> { accepted[0] = true; dialog.dispose(); });
        footer.add(cancel);
        footer.add(ok);
        card.add(footer, BorderLayout.SOUTH);

        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.setVisible(true);
        return accepted[0];
    }

    public static void showSettings(Frame owner, EditorPrefs current, Consumer<EditorPrefs> onApply) {
        JDialog dialog = createCardDialog(owner, 470, 336);
        JPanel card = (JPanel) dialog.getContentPane();

        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        JLabel title = new JLabel("NativeCore Settings");
        title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(14f));
        title.setForeground(NativeCoreTheme.TEXT);
        header.add(title, BorderLayout.WEST);
        header.add(NativeCoreTheme.iconButton("icons/close.svg", 14, "Close", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, dialog::dispose), BorderLayout.EAST);
        card.add(header, BorderLayout.NORTH);

        JPanel form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.setOpaque(false);

        JSpinner fontSpinner = new JSpinner(new SpinnerNumberModel(current.fontSize(), 10, 24, 1));
        fontSpinner.setPreferredSize(new Dimension(72, 28));
        JSpinner tabSpinner = new JSpinner(new SpinnerNumberModel(current.tabSize(), 2, 8, 2));
        tabSpinner.setPreferredSize(new Dimension(72, 28));
        JCheckBox guidesBox = checkBox("Show vertical indent guides", current.indentGuides());
        JCheckBox wrapBox = checkBox("Soft-wrap long lines in editor", current.wordWrap());
        JCheckBox gutterBox = checkBox("Show line numbers & folding chevrons", current.lineNumbers());

        form.add(settingRow("Editor Font Size (JetBrains Mono)", fontSpinner));
        form.add(Box.createVerticalStrut(10));
        form.add(settingRow("Tab & Indent Width (spaces)", tabSpinner));
        form.add(Box.createVerticalStrut(14));
        form.add(guidesBox);
        form.add(Box.createVerticalStrut(8));
        form.add(wrapBox);
        form.add(Box.createVerticalStrut(8));
        form.add(gutterBox);
        card.add(form, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        footer.setOpaque(false);
        JButton cancel = NativeCoreTheme.pillButton("Cancel", null, NativeCoreTheme.CANVAS, NativeCoreTheme.ELEVATED_HOVER, NativeCoreTheme.TEXT, NativeCoreTheme.UI, dialog::dispose);
        JButton apply = NativeCoreTheme.pillButton("Apply", null, NativeCoreTheme.ACCENT, NativeCoreTheme.ACCENT_HOVER, Color.WHITE, NativeCoreTheme.UI_SEMIBOLD, () -> {
            onApply.accept(new EditorPrefs((Integer) fontSpinner.getValue(), (Integer) tabSpinner.getValue(), guidesBox.isSelected(), wrapBox.isSelected(), gutterBox.isSelected()));
            dialog.dispose();
        });
        footer.add(cancel);
        footer.add(apply);
        card.add(footer, BorderLayout.SOUTH);

        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.setVisible(true);
    }

    public static void showShortcuts(Frame owner) {
        JDialog dialog = createCardDialog(owner, 480, 390);
        JPanel card = (JPanel) dialog.getContentPane();

        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        JLabel title = new JLabel("Keyboard Shortcuts");
        title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(14f));
        title.setForeground(NativeCoreTheme.TEXT);
        header.add(title, BorderLayout.WEST);
        header.add(NativeCoreTheme.iconButton("icons/close.svg", 14, "Close", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, dialog::dispose), BorderLayout.EAST);
        card.add(header, BorderLayout.NORTH);

        String[][] rows = {
            {"Command Palette (Files & Actions)", "Ctrl+K / Double Shift"},
            {"Open Workspace Folder", "Ctrl+O"},
            {"Save Active File", "Ctrl+S"},
            {"Close Active Editor Tab", "Ctrl+W"},
            {"Find in Active File", "Ctrl+F"},
            {"Go to Line : Column", "Ctrl+G"},
            {"Run on Android Device", "Shift+F10"},
            {"Toggle Explorer Island", "Alt+1"},
            {"Toggle Terminal Console", "Alt+F12"},
            {"Zoom Editor Font", "Ctrl+= / Ctrl+- / Ctrl+0"}
        };

        JPanel list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setOpaque(false);
        for (String[] pair : rows) {
            JPanel row = new JPanel(new BorderLayout(12, 0));
            row.setOpaque(false);
            row.setBorder(new EmptyBorder(4, 2, 4, 2));
            JLabel left = new JLabel(pair[0]);
            left.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
            left.setForeground(NativeCoreTheme.TEXT);
            JLabel right = new JLabel(pair[1]) {
                @Override protected void paintComponent(Graphics graphics) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(NativeCoreTheme.ISLAND);
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);
                    g.dispose();
                    super.paintComponent(graphics);
                }
            };
            right.setFont(NativeCoreTheme.MONO.deriveFont(11f));
            right.setForeground(NativeCoreTheme.CYAN);
            right.setBorder(new EmptyBorder(2, 8, 2, 8));
            row.add(left, BorderLayout.WEST);
            row.add(right, BorderLayout.EAST);
            list.add(row);
        }
        card.add(list, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        footer.setOpaque(false);
        footer.add(NativeCoreTheme.pillButton("Done", null, NativeCoreTheme.ACCENT, NativeCoreTheme.ACCENT_HOVER, Color.WHITE, NativeCoreTheme.UI_SEMIBOLD, dialog::dispose));
        card.add(footer, BorderLayout.SOUTH);

        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
        dialog.setVisible(true);
    }

    public static Path chooseFolder(Frame owner, Path initialDir) {
        return new FolderPicker(owner, initialDir).pick();
    }

    private static JPanel settingRow(String text, JComponent control) {
        JPanel row = new JPanel(new BorderLayout(12, 0));
        row.setOpaque(false);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel lbl = new JLabel(text);
        lbl.setFont(NativeCoreTheme.UI);
        lbl.setForeground(NativeCoreTheme.TEXT);
        row.add(lbl, BorderLayout.WEST);
        row.add(control, BorderLayout.EAST);
        return row;
    }

    private static JCheckBox checkBox(String text, boolean checked) {
        JCheckBox box = new JCheckBox(text, checked);
        box.setFont(NativeCoreTheme.UI);
        box.setForeground(NativeCoreTheme.TEXT);
        box.setOpaque(false);
        box.setFocusPainted(false);
        box.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        return box;
    }

    private static JDialog createCardDialog(Window owner, int width, int height) {
        JDialog dialog = new JDialog(owner, Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setUndecorated(true);
        dialog.setBackground(new Color(0, 0, 0, 0));
        dialog.setSize(width, height);
        dialog.setLocationRelativeTo(owner);

        JPanel card = new JPanel(new BorderLayout(0, 14)) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(NativeCoreTheme.ELEVATED);
                g.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 24, 24));
                g.setColor(NativeCoreTheme.ELEVATED_ACTIVE);
                g.setStroke(new BasicStroke(1f));
                g.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 24, 24));
                g.dispose();
            }
        };
        card.setOpaque(false);
        card.setBorder(new EmptyBorder(18, 20, 16, 20));
        dialog.setContentPane(card);
        return dialog;
    }

    private static final class FolderPicker extends JDialog {
        private final DefaultListModel<Path> dirModel = new DefaultListModel<>();
        private final JList<Path> dirList = new JList<>(dirModel);
        private final JTextField pathField = new JTextField();
        private final JTextField filterField = new JTextField();
        private final JLabel selectionLabel = new JLabel();
        private final List<Path> currentDirs = new ArrayList<>();
        private Path currentDir;
        private Path chosen;
        private int hoveredRow = -1;

        FolderPicker(Frame owner, Path initialDir) {
            super(owner, "Open Workspace Folder", true);
            setUndecorated(true);
            setBackground(new Color(0, 0, 0, 0));
            setSize(680, 470);
            setLocationRelativeTo(owner);

            JPanel card = new JPanel(new BorderLayout(0, 0)) {
                @Override protected void paintComponent(Graphics graphics) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(NativeCoreTheme.ELEVATED);
                    g.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 24, 24));
                    g.setColor(NativeCoreTheme.ELEVATED_ACTIVE);
                    g.setStroke(new BasicStroke(1f));
                    g.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 24, 24));
                    g.dispose();
                }
            };
            card.setOpaque(false);

            JPanel header = new JPanel(new BorderLayout());
            header.setOpaque(false);
            header.setPreferredSize(new Dimension(1, 42));
            header.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, NativeCoreTheme.HAIRLINE),
                new EmptyBorder(0, 14, 0, 10)
            ));
            JLabel title = new JLabel("Open Workspace Folder", NativeCoreTheme.svg("icons/folder.svg", 16, NativeCoreTheme.ACCENT), SwingConstants.LEFT);
            title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(13.5f));
            title.setForeground(NativeCoreTheme.TEXT);
            title.setIconTextGap(9);
            header.add(title, BorderLayout.WEST);
            header.add(NativeCoreTheme.iconButton("icons/close.svg", 14, "Cancel", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, this::dispose), BorderLayout.EAST);

            JPanel pathBar = new JPanel(new BorderLayout(6, 0));
            pathBar.setOpaque(false);
            pathBar.setBorder(new EmptyBorder(10, 14, 8, 14));
            pathField.setFont(NativeCoreTheme.MONO.deriveFont(12f));
            pathField.setBackground(NativeCoreTheme.ISLAND);
            pathField.setForeground(NativeCoreTheme.TEXT);
            pathField.setCaretColor(NativeCoreTheme.ACCENT);
            pathField.setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
            pathField.setBorder(new EmptyBorder(6, 10, 6, 10));
            pathField.addActionListener(e -> {
                Path p = Path.of(pathField.getText().trim());
                if (Files.isDirectory(p)) navigateTo(p);
            });

            JPanel nav = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
            nav.setOpaque(false);
            nav.add(NativeCoreTheme.pillButton("Up", null, NativeCoreTheme.CANVAS, NativeCoreTheme.ELEVATED_HOVER, NativeCoreTheme.TEXT, NativeCoreTheme.UI, () -> {
                if (currentDir != null && currentDir.getParent() != null) navigateTo(currentDir.getParent());
            }));
            nav.add(NativeCoreTheme.pillButton("+ Folder", null, NativeCoreTheme.CANVAS, NativeCoreTheme.ELEVATED_HOVER, NativeCoreTheme.TEXT, NativeCoreTheme.UI, this::createFolder));
            pathBar.add(pathField, BorderLayout.CENTER);
            pathBar.add(nav, BorderLayout.EAST);

            JPanel top = new JPanel(new BorderLayout());
            top.setOpaque(false);
            top.add(header, BorderLayout.NORTH);
            top.add(pathBar, BorderLayout.SOUTH);
            card.add(top, BorderLayout.NORTH);

            JPanel body = new JPanel(new BorderLayout(10, 0));
            body.setOpaque(false);
            body.setBorder(new EmptyBorder(0, 14, 10, 14));
            body.add(buildQuickPlaces(), BorderLayout.WEST);

            IslandCard listCard = new IslandCard(new BorderLayout());
            filterField.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
            filterField.setBackground(NativeCoreTheme.ISLAND);
            filterField.setForeground(NativeCoreTheme.TEXT);
            filterField.setCaretColor(NativeCoreTheme.ACCENT);
            filterField.setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
            filterField.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, NativeCoreTheme.HAIRLINE),
                new EmptyBorder(7, 12, 7, 12)
            ));
            filterField.putClientProperty("JTextField.placeholderText", "Filter folders…");
            filterField.getDocument().addDocumentListener(new DocumentListener() {
                public void insertUpdate(DocumentEvent e) { applyFilter(); }
                public void removeUpdate(DocumentEvent e) { applyFilter(); }
                public void changedUpdate(DocumentEvent e) { applyFilter(); }
            });
            listCard.add(filterField, BorderLayout.NORTH);

            dirList.setOpaque(false);
            dirList.setBackground(NativeCoreTheme.ISLAND);
            dirList.setFixedCellHeight(28);
            dirList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            dirList.setFocusable(false);
            dirList.setBorder(new EmptyBorder(4, 6, 4, 6));
            dirList.setCellRenderer((list, path, index, selected, focus) -> {
                String name = path.getFileName() == null ? path.toString() : path.getFileName().toString();
                JPanel row = new JPanel(new BorderLayout()) {
                    @Override protected void paintComponent(Graphics graphics) {
                        if (!selected && index != hoveredRow) return;
                        Graphics2D g = (Graphics2D) graphics.create();
                        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        g.setColor(selected ? NativeCoreTheme.SELECTION_BG : NativeCoreTheme.ELEVATED);
                        g.fillRoundRect(0, 1, getWidth(), getHeight() - 2, 10, 10);
                        g.dispose();
                    }
                };
                row.setOpaque(false);
                row.setBorder(new EmptyBorder(0, 8, 0, 8));
                JLabel lbl = new JLabel(name, NativeCoreTheme.svg("icons/folder.svg", 15, selected ? NativeCoreTheme.SELECTION_FG : NativeCoreTheme.ICON_DEFAULT), SwingConstants.LEFT);
                lbl.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
                lbl.setForeground(selected ? NativeCoreTheme.SELECTION_FG : NativeCoreTheme.TEXT);
                lbl.setIconTextGap(8);
                row.add(lbl, BorderLayout.CENTER);
                return row;
            });

            MouseAdapter listMouse = new MouseAdapter() {
                @Override public void mouseMoved(MouseEvent e) {
                    int idx = dirList.locationToIndex(e.getPoint());
                    Rectangle b = idx >= 0 ? dirList.getCellBounds(idx, idx) : null;
                    int next = (b != null && b.contains(e.getPoint())) ? idx : -1;
                    if (next != hoveredRow) {
                        hoveredRow = next;
                        dirList.setCursor(Cursor.getPredefinedCursor(next >= 0 ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                        dirList.repaint();
                    }
                }
                @Override public void mouseExited(MouseEvent e) { hoveredRow = -1; dirList.setCursor(Cursor.getDefaultCursor()); dirList.repaint(); }
                @Override public void mouseClicked(MouseEvent e) {
                    Path sel = dirList.getSelectedValue();
                    if (sel == null) return;
                    updateSelectionLabel();
                    if (e.getClickCount() == 2) navigateTo(sel);
                }
            };
            dirList.addMouseListener(listMouse);
            dirList.addMouseMotionListener(listMouse);
            dirList.addListSelectionListener(e -> updateSelectionLabel());

            JScrollPane scroll = new JScrollPane(dirList);
            NativeCoreTheme.styleScrollPane(scroll);
            listCard.add(scroll, BorderLayout.CENTER);
            body.add(listCard, BorderLayout.CENTER);
            card.add(body, BorderLayout.CENTER);

            JPanel footer = new JPanel(new BorderLayout(10, 0));
            footer.setOpaque(false);
            footer.setPreferredSize(new Dimension(1, 48));
            footer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, NativeCoreTheme.HAIRLINE),
                new EmptyBorder(0, 14, 0, 14)
            ));
            selectionLabel.setFont(NativeCoreTheme.MONO.deriveFont(11.5f));
            selectionLabel.setForeground(NativeCoreTheme.MUTED);
            footer.add(selectionLabel, BorderLayout.CENTER);

            JPanel footerButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 10));
            footerButtons.setOpaque(false);
            footerButtons.add(NativeCoreTheme.pillButton("Cancel", null, NativeCoreTheme.CANVAS, NativeCoreTheme.ELEVATED_HOVER, NativeCoreTheme.TEXT, NativeCoreTheme.UI, this::dispose));
            footerButtons.add(NativeCoreTheme.pillButton("Open Folder", null, NativeCoreTheme.ACCENT, NativeCoreTheme.ACCENT_HOVER, Color.WHITE, NativeCoreTheme.UI_SEMIBOLD, this::confirm));
            footer.add(footerButtons, BorderLayout.EAST);
            card.add(footer, BorderLayout.SOUTH);

            setContentPane(card);
            getRootPane().registerKeyboardAction(e -> dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
            navigateTo(resolveInitial(initialDir));
        }

        Path pick() {
            setVisible(true);
            return chosen;
        }

        private JPanel buildQuickPlaces() {
            JPanel places = new JPanel();
            places.setLayout(new BoxLayout(places, BoxLayout.Y_AXIS));
            places.setOpaque(false);
            places.setPreferredSize(new Dimension(148, 1));
            Path home = Path.of(System.getProperty("user.home", "."));
            addPlace(places, "Desktop", home.resolve("Desktop"));
            addPlace(places, "Documents", home.resolve("Documents"));
            addPlace(places, "Downloads", home.resolve("Downloads"));
            addPlace(places, "Home", home);
            places.add(Box.createVerticalStrut(8));
            for (File root : File.listRoots()) addPlace(places, root.getPath(), root.toPath());
            places.add(Box.createVerticalGlue());
            return places;
        }

        private void addPlace(JPanel container, String label, Path target) {
            if (!Files.isDirectory(target)) return;
            JButton btn = NativeCoreTheme.pillButton(label, NativeCoreTheme.svg("icons/folder.svg", 14, NativeCoreTheme.ICON_DEFAULT), new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, NativeCoreTheme.TEXT, NativeCoreTheme.UI, () -> navigateTo(target));
            btn.setHorizontalAlignment(SwingConstants.LEFT);
            btn.setAlignmentX(Component.LEFT_ALIGNMENT);
            btn.setMaximumSize(new Dimension(148, 28));
            container.add(btn);
            container.add(Box.createVerticalStrut(2));
        }

        private static Path resolveInitial(Path initial) {
            if (initial != null && Files.isDirectory(initial)) return initial;
            Path desktop = Path.of(System.getProperty("user.home", "."), "Desktop");
            return Files.isDirectory(desktop) ? desktop : Path.of(System.getProperty("user.home", "."));
        }

        private void navigateTo(Path dir) {
            if (dir == null || !Files.isDirectory(dir)) return;
            currentDir = dir.toAbsolutePath().normalize();
            pathField.setText(currentDir.toString());
            filterField.setText("");
            currentDirs.clear();
            try (var stream = Files.list(currentDir)) {
                stream.filter(Files::isDirectory)
                    .filter(p -> !p.getFileName().toString().startsWith("."))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .forEach(currentDirs::add);
            } catch (Exception ignored) { }
            applyFilter();
            updateSelectionLabel();
        }

        private void applyFilter() {
            String q = filterField.getText().trim().toLowerCase(Locale.ROOT);
            dirModel.clear();
            for (Path p : currentDirs) {
                if (q.isEmpty() || p.getFileName().toString().toLowerCase(Locale.ROOT).contains(q)) dirModel.addElement(p);
            }
        }

        private void createFolder() {
            if (currentDir == null) return;
            String name = prompt(this, "Create Folder", "Folder name inside " + currentDir.getFileName(), "");
            if (name == null || name.isBlank()) return;
            try {
                Path created = currentDir.resolve(name.trim());
                Files.createDirectories(created);
                navigateTo(created);
            } catch (Exception ignored) { }
        }

        private void updateSelectionLabel() {
            Path target = dirList.getSelectedValue() != null ? dirList.getSelectedValue() : currentDir;
            selectionLabel.setText(target == null ? "" : target.toString());
        }

        private void confirm() {
            chosen = dirList.getSelectedValue() != null ? dirList.getSelectedValue() : currentDir;
            dispose();
        }
    }
}
