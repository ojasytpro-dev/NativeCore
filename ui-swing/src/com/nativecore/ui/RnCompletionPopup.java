package com.nativecore.ui;

import com.nativecore.ui.RnCodeIntel.CompletionItem;
import com.nativecore.ui.RnCodeIntel.Kind;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import java.util.function.Consumer;

/**
 * JetBrains-styled floating IntelliSense popup (#1E2028, 1px #353945 border, 8px radius)
 * displaying React Native components, hooks, props, styles, and Live Templates.
 */
public final class RnCompletionPopup extends JWindow {
    private static final Color POPUP_BG = Color.decode("#1E2028");
    private static final Color POPUP_BORDER = Color.decode("#353945");
    private static final Color FOOTER_BG = Color.decode("#181A21");

    private final DefaultListModel<CompletionItem> model = new DefaultListModel<>();
    private final JList<CompletionItem> list = new JList<>(model);
    private final JLabel footerDoc = new JLabel();
    private Consumer<CompletionItem> onAccept = item -> { };
    private int replaceStart;

    public RnCompletionPopup(Window owner) {
        super(owner);
        setFocusableWindowState(false);
        setAutoRequestFocus(false);
        setBackground(new Color(0, 0, 0, 0));

        JPanel card = new JPanel(new BorderLayout(0, 0)) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1f, getHeight() - 1f, 16, 16);
                g.setColor(POPUP_BG);
                g.fill(shape);
                g.setColor(POPUP_BORDER);
                g.setStroke(new BasicStroke(1f));
                g.draw(shape);
                g.dispose();
            }
        };
        card.setOpaque(false);
        card.setBorder(new EmptyBorder(4, 4, 4, 4));

        list.setOpaque(false);
        list.setFixedCellHeight(26);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new ItemRenderer());
        list.addListSelectionListener(e -> updateFooter());
        list.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int idx = list.locationToIndex(e.getPoint());
                if (idx >= 0) {
                    list.setSelectedIndex(idx);
                    if (e.getClickCount() >= 2) acceptSelected();
                }
            }
        });

        JScrollPane scroll = new JScrollPane(list);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        card.add(scroll, BorderLayout.CENTER);

        JPanel footer = new JPanel(new BorderLayout(8, 0)) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setColor(FOOTER_BG);
                g.fillRect(0, 0, getWidth(), getHeight());
                g.dispose();
            }
        };
        footer.setOpaque(false);
        footer.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, Color.decode("#2A2D37")),
            new EmptyBorder(4, 8, 4, 8)
        ));
        footerDoc.setFont(NativeCoreTheme.UI.deriveFont(11.5f));
        footerDoc.setForeground(NativeCoreTheme.MUTED);
        JLabel hint = new JLabel("Tab/Enter");
        hint.setFont(NativeCoreTheme.MONO.deriveFont(10.5f));
        hint.setForeground(NativeCoreTheme.DIM);
        footer.add(footerDoc, BorderLayout.CENTER);
        footer.add(hint, BorderLayout.EAST);
        card.add(footer, BorderLayout.SOUTH);

        setContentPane(card);
    }

    public void showSuggestions(Point screenPoint, int replaceStart, List<CompletionItem> items, Consumer<CompletionItem> onAccept) {
        if (items == null || items.isEmpty()) {
            setVisible(false);
            return;
        }
        this.replaceStart = replaceStart;
        this.onAccept = onAccept;
        model.clear();
        for (CompletionItem item : items) model.addElement(item);
        list.setSelectedIndex(0);
        list.ensureIndexIsVisible(0);
        updateFooter();

        int visibleRows = Math.min(9, items.size());
        int h = visibleRows * 26 + 38;
        setSize(495, h);
        setLocation(screenPoint.x, screenPoint.y);
        if (!isVisible()) setVisible(true);
    }

    public int replaceStart() { return replaceStart; }

    public void moveSelection(int delta) {
        if (!isVisible() || model.isEmpty()) return;
        int next = Math.max(0, Math.min(model.size() - 1, list.getSelectedIndex() + delta));
        list.setSelectedIndex(next);
        list.ensureIndexIsVisible(next);
    }

    public boolean acceptSelected() {
        if (!isVisible()) return false;
        CompletionItem item = list.getSelectedValue();
        setVisible(false);
        if (item != null && onAccept != null) onAccept.accept(item);
        return item != null;
    }

    private void updateFooter() {
        CompletionItem sel = list.getSelectedValue();
        footerDoc.setText(sel != null ? sel.detail() : "");
    }

    private static final class ItemRenderer implements ListCellRenderer<CompletionItem> {
        @Override
        public Component getListCellRendererComponent(JList<? extends CompletionItem> list, CompletionItem value, int index, boolean isSelected, boolean cellHasFocus) {
            JPanel row = new JPanel(new BorderLayout(8, 0)) {
                @Override protected void paintComponent(Graphics graphics) {
                    if (isSelected) {
                        Graphics2D g = (Graphics2D) graphics.create();
                        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        g.setColor(NativeCoreTheme.SELECTION_BG);
                        g.fillRoundRect(0, 1, getWidth(), getHeight() - 2, 10, 10);
                        g.dispose();
                    }
                }
            };
            row.setOpaque(false);
            row.setBorder(new EmptyBorder(2, 6, 2, 8));

            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 1));
            left.setOpaque(false);

            String glyph = switch (value.kind()) {
                case COMPONENT -> "C";
                case HOOK -> "f";
                case PROP -> "p";
                case STYLE -> "T";
                case SNIPPET -> "S";
                case MODULE -> "m";
            };
            Color badgeColor = switch (value.kind()) {
                case COMPONENT -> NativeCoreTheme.ACCENT;
                case HOOK -> NativeCoreTheme.CYAN;
                case PROP -> NativeCoreTheme.AMBER;
                case STYLE -> NativeCoreTheme.EMERALD;
                case SNIPPET -> NativeCoreTheme.SYN_CONSTANT;
                case MODULE -> NativeCoreTheme.MUTED;
            };

            JLabel badge = new JLabel(glyph, SwingConstants.CENTER) {
                @Override protected void paintComponent(Graphics graphics) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(new Color(badgeColor.getRed(), badgeColor.getGreen(), badgeColor.getBlue(), 42));
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                    g.dispose();
                    super.paintComponent(graphics);
                }
            };
            badge.setPreferredSize(new Dimension(18, 18));
            badge.setFont(NativeCoreTheme.MONO.deriveFont(Font.BOLD, 11f));
            badge.setForeground(badgeColor);
            left.add(badge);

            JLabel name = new JLabel(value.label());
            name.setFont(NativeCoreTheme.MONO.deriveFont(Font.BOLD, 12.5f));
            name.setForeground(isSelected ? Color.WHITE : NativeCoreTheme.TEXT);
            left.add(name);

            if (value.kind() == Kind.SNIPPET) {
                JLabel tag = new JLabel("Tab");
                tag.setFont(NativeCoreTheme.MONO.deriveFont(10.5f));
                tag.setForeground(NativeCoreTheme.SYN_CONSTANT);
                left.add(tag);
            }
            row.add(left, BorderLayout.WEST);

            String detailText = value.detail() == null ? "" : value.detail();
            if (detailText.length() > 28) detailText = detailText.substring(0, 27) + "\u2026";
            JLabel mid = new JLabel(detailText);
            mid.setFont(NativeCoreTheme.UI.deriveFont(11.5f));
            mid.setForeground(isSelected ? Color.decode("#C5CBD6") : NativeCoreTheme.DIM);
            mid.setBorder(new EmptyBorder(0, 12, 0, 12));
            row.add(mid, BorderLayout.CENTER);

            JLabel source = new JLabel(value.sourceModule());
            source.setFont(NativeCoreTheme.UI.deriveFont(11f));
            source.setForeground(isSelected ? Color.decode("#D1D5DB") : NativeCoreTheme.META_GRAY);
            row.add(source, BorderLayout.EAST);

            return row;
        }
    }
}
