package com.nativecore.ui;

import nativecore.BackendBridge;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rtextarea.ExpandedFoldRenderStrategy;
import org.fife.ui.rtextarea.FoldIndicatorStyle;
import org.fife.ui.rtextarea.Gutter;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.fife.ui.rtextarea.SearchContext;
import org.fife.ui.rtextarea.SearchEngine;
import org.fife.ui.rtextarea.SearchResult;
import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.BadLocationException;
import javax.swing.text.Highlighter;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Center-Top Island (#1B1C20): 38px elevated tab strip, 26px breadcrumb bar, inline Ctrl+F, and RSyntaxTextArea. */
public final class EditorIsland extends IslandCard {
    public static final class Tab {
        public String path;
        public final CodeArea text;
        final RTextScrollPane scroll;
        final JPanel panel;
        String saved;
        private TabChip chip;

        public final boolean isImage;
        final AtomicLong docVersion = new AtomicLong();
        volatile boolean dirtyFlag;
        final List<RnCodeIntel.Diagnostic> diagnostics = new ArrayList<>();
        final List<Object> highlightTags = new ArrayList<>();

        Tab(String path, String content, Path workspaceRoot, Overlays.EditorPrefs prefs) {
            this.path = path;
            this.saved = content;
            this.isImage = isImageAsset(path);
            this.text = new CodeArea(isImage ? "" : content);
            text.setEditable(true);
            text.setEnabled(true);
            text.setSyntaxEditingStyle(syntax(path));
            text.setCodeFoldingEnabled(true);
            text.setCloseCurlyBraces(true);
            text.setAutoIndentEnabled(true);
            text.setMarkOccurrences(true);
            text.setMarginLineEnabled(false);
            text.setMarginLinePosition(9999);
            text.setMarginLineColor(new Color(0, 0, 0, 0));
            text.setPaintTabLines(false);
            text.setAntiAliasingEnabled(true);
            text.setTabLineColor(NativeCoreTheme.INDENT_GUIDE);
            NativeCoreTheme.applySyntaxTheme(text);
            text.setMarginLineEnabled(false);
            text.setMarginLinePosition(9999);
            text.setMarginLineColor(new Color(0, 0, 0, 0));
            text.setPaintTabLines(false);
            text.setBorder(BorderFactory.createEmptyBorder());
            text.setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
            text.setMargin(new Insets(8, 12, 12, 12));

            scroll = new RTextScrollPane(text);
            NativeCoreTheme.styleScrollPane(scroll);

            Gutter gutter = scroll.getGutter();
            gutter.setBackground(NativeCoreTheme.ISLAND);
            gutter.setLineNumberColor(NativeCoreTheme.GUTTER);
            gutter.setCurrentLineNumberColor(NativeCoreTheme.TEXT);
            gutter.setBorderColor(NativeCoreTheme.ISLAND);
            gutter.setIconRowHeaderEnabled(true);
            gutter.setIconRowHeaderInheritsGutterBackground(true);
            gutter.setFoldIndicatorEnabled(true);
            gutter.setFoldIndicatorStyle(FoldIndicatorStyle.MODERN);
            gutter.setExpandedFoldRenderStrategy(ExpandedFoldRenderStrategy.ALWAYS);
            gutter.setFoldIndicatorForeground(NativeCoreTheme.GUTTER);
            gutter.setFoldIndicatorArmedForeground(NativeCoreTheme.ICON_DEFAULT);
            gutter.setFoldBackground(NativeCoreTheme.ISLAND);
            gutter.setArmedFoldBackground(NativeCoreTheme.ELEVATED);

            applyPrefs(prefs);

            panel = new JPanel(new BorderLayout());
            panel.setBackground(NativeCoreTheme.ISLAND);
            if (isImage) {
                panel.add(buildImagePreviewPanel(workspaceRoot, path), BorderLayout.CENTER);
            } else {
                panel.add(scroll, BorderLayout.CENTER);
                text.getFoldManager().reparse();
                text.setCaretPosition(0);
            }
        }

        private static boolean isImageAsset(String p) {
            String l = p.toLowerCase(Locale.ROOT);
            return l.endsWith(".png") || l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".webp") || l.endsWith(".gif");
        }

        private static JPanel buildImagePreviewPanel(Path root, String relPath) {
            JPanel wrap = new JPanel(new GridBagLayout());
            wrap.setBackground(NativeCoreTheme.ISLAND);
            JPanel stack = new JPanel();
            stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
            stack.setOpaque(false);
            try {
                if (root != null && Files.isRegularFile(root.resolve(relPath))) {
                    BufferedImage img = ImageIO.read(root.resolve(relPath).toFile());
                    if (img != null) {
                        int maxW = 360, maxH = 360;
                        double scale = Math.min(1.0, Math.min(maxW / (double) img.getWidth(), maxH / (double) img.getHeight()));
                        int dw = Math.max(24, (int) Math.round(img.getWidth() * scale));
                        int dh = Math.max(24, (int) Math.round(img.getHeight() * scale));
                        Image scaled = img.getScaledInstance(dw, dh, Image.SCALE_SMOOTH);
                        JLabel pic = new JLabel(new ImageIcon(scaled));
                        pic.setAlignmentX(Component.CENTER_ALIGNMENT);
                        stack.add(pic);
                        stack.add(Box.createVerticalStrut(14));
                        String density = relPath.contains("@3x") ? "@3x" : (relPath.contains("@2x") ? "@2x" : "@1x");
                        JLabel meta = new JLabel(img.getWidth() + " \u00D7 " + img.getHeight() + " px  \u00B7  " + density);
                        meta.setFont(NativeCoreTheme.MONO.deriveFont(12.5f));
                        meta.setForeground(NativeCoreTheme.MUTED);
                        meta.setAlignmentX(Component.CENTER_ALIGNMENT);
                        stack.add(meta);
                    }
                }
            } catch (Exception ignored) { }
            wrap.add(stack);
            return wrap;
        }

        void applyPrefs(Overlays.EditorPrefs prefs) {
            float sz = prefs.fontSize() == 14 ? 14.5f : (float) prefs.fontSize();
            Font font = NativeCoreTheme.MONO.deriveFont(sz);
            text.setFont(font);
            text.setTabSize(prefs.tabSize());
            text.setShowIndentGuides(prefs.indentGuides());
            text.setPaintTabLines(false);
            text.setMarginLineEnabled(false);
            text.setMarginLinePosition(9999);
            text.setMarginLineColor(new Color(0, 0, 0, 0));
            text.setLineWrap(prefs.wordWrap());
            text.setWrapStyleWord(prefs.wordWrap());
            scroll.setLineNumbersEnabled(prefs.lineNumbers());
            scroll.getGutter().setLineNumberFont(font);
            scroll.getGutter().setFoldIndicatorEnabled(prefs.lineNumbers());
        }

        boolean dirty() {
            return !isImage && dirtyFlag;
        }

        void recomputeExactDirty() {
            if (!isImage) dirtyFlag = !text.getText().equals(saved);
        }

        private static String syntax(String path) {
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".tsx") || lower.endsWith(".ts")) return SyntaxConstants.SYNTAX_STYLE_TYPESCRIPT;
            if (lower.endsWith(".jsx") || lower.endsWith(".js")) return SyntaxConstants.SYNTAX_STYLE_JAVASCRIPT;
            if (lower.endsWith(".json")) return SyntaxConstants.SYNTAX_STYLE_JSON;
            if (lower.endsWith(".css") || lower.endsWith(".scss")) return SyntaxConstants.SYNTAX_STYLE_CSS;
            if (lower.endsWith(".xml")) return SyntaxConstants.SYNTAX_STYLE_XML;
            if (lower.endsWith(".java")) return SyntaxConstants.SYNTAX_STYLE_JAVA;
            if (lower.endsWith(".md")) return SyntaxConstants.SYNTAX_STYLE_MARKDOWN;
            return SyntaxConstants.SYNTAX_STYLE_NONE;
        }
    }

    /** RSyntaxTextArea with 1.45x line height feel, 1px vertical indent guides, and TSX/Darcula token colors. */
    public static final class CodeArea extends RSyntaxTextArea {
        private boolean showIndentGuides = true;

        CodeArea(String content) { super(content); }

        void setShowIndentGuides(boolean show) { this.showIndentGuides = show; repaint(); }

        @Override public Color getForegroundForToken(Token t) {
            if (t != null && t.getType() == Token.IDENTIFIER) {
                String lexeme = t.getLexeme();
                if (lexeme != null && !lexeme.isEmpty()) {
                    Token next = t.getNextToken();
                    while (next != null && next.isWhitespace()) next = next.getNextToken();
                    if (next != null && "(".equals(next.getLexeme())) return NativeCoreTheme.SYN_FUNCTION;
                    if (Character.isUpperCase(lexeme.charAt(0))) return NativeCoreTheme.SYN_TYPE;
                }
            }
            return super.getForegroundForToken(t);
        }

        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            if (!showIndentGuides) return;
            Graphics2D g = (Graphics2D) graphics.create();
            g.setColor(NativeCoreTheme.INDENT_GUIDE);
            FontMetrics fm = getFontMetrics(getFont());
            int spaceWidth = Math.max(1, fm.charWidth(' '));
            int tabSize = Math.max(2, getTabSize());
            int lineHeight = Math.max(1, getLineHeight());
            Insets insets = getInsets();
            Rectangle clip = g.getClipBounds();
            int first = Math.max(0, (clip.y - insets.top) / lineHeight);
            int last = Math.min(getLineCount() - 1, (clip.y + clip.height - insets.top) / lineHeight + 1);
            for (int line = first; line <= last; line++) {
                try {
                    int s = getLineStartOffset(line);
                    int e = getLineEndOffset(line);
                    String txt = getText(s, Math.max(0, e - s));
                    int spaces = 0;
                    for (int i = 0; i < txt.length(); i++) {
                        char ch = txt.charAt(i);
                        if (ch == ' ') spaces++;
                        else if (ch == '\t') spaces += tabSize - (spaces % tabSize);
                        else break;
                    }
                    int y = insets.top + line * lineHeight;
                    for (int col = tabSize; col < spaces; col += tabSize) {
                        int x = insets.left + col * spaceWidth;
                        g.drawLine(x, y, x, y + lineHeight);
                    }
                } catch (Exception ignored) { }
            }
            g.dispose();
        }
    }

    private final Map<String, Tab> tabs = new LinkedHashMap<>();
    private final List<Tab> order = new ArrayList<>();
    private final JPanel tabStrip = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
    private final JPanel topChrome = new JPanel(new BorderLayout());
    private final JPanel breadcrumbBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 2));
    private final JPanel findBar = new JPanel(new BorderLayout(8, 0));
    private final JTextField findField = new JTextField();
    private final JLabel findCount = new JLabel("0 results");
    private final JToggleButton matchCaseToggle = new JToggleButton("Cc");
    private final CardLayout bodyCards = new CardLayout();
    private final JPanel body = new JPanel(bodyCards);

    private final RnCodeIntel intel = new RnCodeIntel();
    private BackendBridge bridge;
    private final ExecutorService intelExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "nativecore-intel");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService deltaQueue = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "nativecore-delta-queue");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean isProgrammaticLoad;
    private RnCompletionPopup completionPopup;
    private final javax.swing.Timer diagTimer;
    private final javax.swing.Timer completionTimer;
    private Tab pendingCompletionTab;
    private final JPanel diagBar = new JPanel(new BorderLayout(8, 0));
    private final JLabel diagMessage = new JLabel();
    private final JButton diagFixBtn = new JButton("Quick Fix");
    private RnCodeIntel.Diagnostic currentLineDiag;
    private boolean lastDiagVisible;
    private String lastDiagMsg = "";
    private Consumer<List<RnCodeIntel.InspectedNode>> onTreeParsed = nodes -> { };

    private Overlays.EditorPrefs prefs = new Overlays.EditorPrefs(14, 2, true, false, true);
    private Tab activeTab;
    private String workspaceName = "NativeCore";
    private Path workspaceRoot;
    private Consumer<String> onBreadcrumbSelect = p -> { };
    private Consumer<String> onBreadcrumbOpenFile = p -> { };
    private BiConsumer<String, Integer> onGoToDefinition = (p, l) -> { };
    private Consumer<String> onTabSelected = p -> { };
    private Runnable caretChanged = () -> { };
    private Runnable openFolderAction = () -> { };
    private Runnable newExpoAppAction = () -> { };
    private Runnable cloneRepoAction = () -> { };
    private Consumer<Path> openRecentAction = p -> { };
    private final JPanel recentListPanel = new JPanel();

    public EditorIsland() {
        super(new BorderLayout());
        setMinimumSize(new Dimension(360, 180));

        // 35px JetBrains Islands Tab Strip merged seamlessly with 24px Breadcrumb Bar on #1E1F22
        tabStrip.setOpaque(false);
        tabStrip.setBorder(new EmptyBorder(0, 6, 0, 6));
        JScrollPane tabScroll = new JScrollPane(tabStrip, JScrollPane.VERTICAL_SCROLLBAR_NEVER, JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        NativeCoreTheme.styleScrollPane(tabScroll);
        tabScroll.setPreferredSize(new Dimension(1, 35));
        tabScroll.getHorizontalScrollBar().setPreferredSize(new Dimension(0, 0));

        JPanel rightIcons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 3));
        rightIcons.setOpaque(false);
        rightIcons.add(NativeCoreTheme.iconButton("icons/search.svg", 14, "Find in File (Ctrl+F)", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, this::openFindBar));

        JPanel tabRow = new JPanel(new BorderLayout());
        tabRow.setOpaque(false);
        tabRow.add(tabScroll, BorderLayout.CENTER);
        tabRow.add(rightIcons, BorderLayout.EAST);

        // 24px Flat Breadcrumb Bar (no inner border)
        breadcrumbBar.setOpaque(false);
        breadcrumbBar.setPreferredSize(new Dimension(1, 24));
        breadcrumbBar.setBorder(new EmptyBorder(0, 12, 2, 12));

        // Inline Diagnostic & Quick-Fix Strip
        diagBar.setBackground(NativeCoreTheme.ELEVATED);
        diagBar.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1, 0, 0, 0, NativeCoreTheme.ISLAND_BORDER),
            new EmptyBorder(4, 14, 4, 12)
        ));
        diagMessage.setFont(NativeCoreTheme.UI.deriveFont(12f));
        diagMessage.setForeground(Color.decode("#FCA5A5"));
        diagFixBtn.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(11.5f));
        diagFixBtn.setForeground(Color.WHITE);
        diagFixBtn.setBackground(NativeCoreTheme.ACCENT);
        diagFixBtn.setFocusPainted(false);
        diagFixBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        diagFixBtn.addActionListener(e -> applyActiveQuickFix());
        diagBar.add(diagMessage, BorderLayout.CENTER);
        diagBar.add(diagFixBtn, BorderLayout.EAST);
        diagBar.setVisible(false);

        buildFindBar();

        JPanel northWrap = new JPanel(new BorderLayout());
        northWrap.setOpaque(false);
        northWrap.add(tabRow, BorderLayout.NORTH);

        JPanel belowChrome = new JPanel(new BorderLayout());
        belowChrome.setOpaque(false);
        belowChrome.add(findBar, BorderLayout.NORTH);
        belowChrome.add(diagBar, BorderLayout.SOUTH);

        topChrome.setOpaque(false);
        topChrome.add(northWrap, BorderLayout.NORTH);
        topChrome.add(belowChrome, BorderLayout.SOUTH);
        add(topChrome, BorderLayout.NORTH);

        body.setOpaque(false);
        body.add(buildEmptyState(), "__empty__");
        add(body, BorderLayout.CENTER);
        updateEmptyMode();

        diagTimer = new javax.swing.Timer(150, e -> refreshActiveDiagnostics());
        diagTimer.setRepeats(false);

        completionTimer = new javax.swing.Timer(150, e -> {
            if (pendingCompletionTab != null && pendingCompletionTab == activeTab) {
                dispatchBackgroundCompletion(pendingCompletionTab, true);
            }
        });
        completionTimer.setRepeats(false);
    }

    public void setBridge(BackendBridge bridge) { this.bridge = bridge; }

    JComponent breadcrumbs() { return breadcrumbBar; }

    public void setWelcomeActions(
        Runnable onOpenFolder,
        Runnable onNewExpoApp,
        Runnable onCloneRepo,
        Consumer<Path> onOpenRecent
    ) {
        this.openFolderAction = onOpenFolder;
        this.newExpoAppAction = onNewExpoApp;
        this.cloneRepoAction = onCloneRepo;
        this.openRecentAction = onOpenRecent;
    }

    public void setRecentWorkspaces(List<Path> paths) {
        recentListPanel.removeAll();
        if (paths == null || paths.isEmpty()) {
            JLabel none = new JLabel("No recent React Native workspaces yet");
            none.setFont(NativeCoreTheme.UI.deriveFont(12f));
            none.setForeground(NativeCoreTheme.DIM);
            recentListPanel.add(none);
        } else {
            for (Path p : paths) {
                String name = p.getFileName() == null ? p.toString() : p.getFileName().toString();
                recentListPanel.add(recentRow(name, p.toString(), () -> openRecentAction.accept(p)));
                recentListPanel.add(Box.createVerticalStrut(4));
            }
        }
        recentListPanel.revalidate();
        recentListPanel.repaint();
    }

    public List<String> openTabPaths() {
        List<String> paths = new ArrayList<>();
        for (Tab t : order) paths.add(t.path);
        return paths;
    }

    public void jumpToLine(int line) {
        if (activeTab == null) return;
        int idx = Math.max(0, Math.min(activeTab.text.getLineCount() - 1, line - 1));
        try {
            activeTab.text.setCaretPosition(activeTab.text.getLineStartOffset(idx));
            activeTab.text.requestFocusInWindow();
        } catch (Exception ignored) { }
    }

    public void setBreadcrumbContext(Path workspaceRoot, String workspaceName, Consumer<String> onRevealPath, Consumer<String> onOpenRelFile) {
        this.workspaceRoot = workspaceRoot;
        this.workspaceName = workspaceName == null || workspaceName.isBlank() ? "NativeCore" : workspaceName;
        this.onBreadcrumbSelect = onRevealPath;
        this.onBreadcrumbOpenFile = onOpenRelFile;
        intel.setWorkspace(workspaceRoot);
        refreshBreadcrumbs();
    }

    public void onCaretChanged(Runnable listener) { this.caretChanged = listener; }
    public void onTabSelected(Consumer<String> listener) { this.onTabSelected = listener; }
    public void onGoToDefinition(BiConsumer<String, Integer> listener) { this.onGoToDefinition = listener; }
    public void onTreeParsed(Consumer<List<RnCodeIntel.InspectedNode>> listener) {
        this.onTreeParsed = listener != null ? listener : nodes -> { };
    }
    public Overlays.EditorPrefs editorPrefs() { return prefs; }

    public void applyEditorPrefs(Overlays.EditorPrefs next) {
        this.prefs = next;
        for (Tab tab : order) tab.applyPrefs(next);
    }

    public void adjustFontSize(int delta) {
        int next = delta == 0 ? 13 : Math.clamp(prefs.fontSize() + delta, 10, 24);
        applyEditorPrefs(new Overlays.EditorPrefs(next, prefs.tabSize(), prefs.indentGuides(), prefs.wordWrap(), prefs.lineNumbers()));
    }

    public int toggleTabSize() {
        int next = prefs.tabSize() == 2 ? 4 : 2;
        applyEditorPrefs(new Overlays.EditorPrefs(prefs.fontSize(), next, prefs.indentGuides(), prefs.wordWrap(), prefs.lineNumbers()));
        return next;
    }

    public void goToLineDialog(Component parent) {
        if (activeTab == null) return;
        String input = Overlays.prompt(parent, "Go to Line:Column", "Enter line or line:column (e.g. 24 or 24:8)", "");
        if (input == null || input.isBlank()) return;
        String[] parts = input.trim().split(":");
        try {
            int line = Math.max(1, Integer.parseInt(parts[0].trim()));
            int col = parts.length > 1 ? Math.max(1, Integer.parseInt(parts[1].trim())) : 1;
            int idx = Math.min(Math.max(0, line - 1), Math.max(0, activeTab.text.getLineCount() - 1));
            int start = activeTab.text.getLineStartOffset(idx);
            int end = activeTab.text.getLineEndOffset(idx);
            activeTab.text.setCaretPosition(Math.min(Math.max(start, start + col - 1), Math.max(start, end - 1)));
            activeTab.text.requestFocusInWindow();
        } catch (Exception ignored) { }
    }

    public void openFindBar() {
        if (activeTab == null) return;
        findBar.setVisible(true);
        String sel = activeTab.text.getSelectedText();
        if (sel != null && !sel.isBlank() && !sel.contains("\n")) findField.setText(sel);
        revalidate();
        SwingUtilities.invokeLater(() -> { findField.requestFocusInWindow(); findField.selectAll(); });
    }

    public void reset() {
        for (Tab tab : order) body.remove(tab.panel);
        tabs.clear();
        order.clear();
        tabStrip.removeAll();
        activeTab = null;
        findBar.setVisible(false);
        diagBar.setVisible(false);
        if (completionPopup != null) completionPopup.setVisible(false);
        updateEmptyMode();
    }

    public boolean select(String path) {
        Tab target = tabs.get(path);
        if (target == null) return false;
        if (activeTab == target) return true;
        setActive(target);
        return true;
    }

    public void open(String path, String content) {
        if (select(path)) return;
        isProgrammaticLoad = true;
        Tab tab;
        try {
            tab = new Tab(path, content, workspaceRoot, prefs);
        } finally {
            isProgrammaticLoad = false;
        }
        TabChip chip = new TabChip(tab);
        tab.chip = chip;
        tabs.put(path, tab);
        order.add(tab);
        tabStrip.add(chip);
        body.add(tab.panel, path);
        if (!tab.isImage) {
            wireCodeIntelligence(tab);
            if (bridge != null) {
                final String initContent = content;
                deltaQueue.submit(() -> {
                    try {
                        BackendBridge.EditorAnalysis analysis = bridge.editorOpen(path, initContent, 0L).join();
                        SwingUtilities.invokeLater(() -> {
                            if (activeTab == tab && tab.docVersion.get() == analysis.revision()) {
                                applyRustAnalysis(tab, analysis);
                            }
                        });
                    } catch (Exception ignored) { }
                });
            }
            tab.text.getDocument().addDocumentListener(new DocumentListener() {
                private void handleEdit(DocumentEvent e) {
                    if (isProgrammaticLoad) return;
                    long rev = tab.docVersion.incrementAndGet();
                    int offset = e.getOffset();
                    int deletedLen = e.getType() == DocumentEvent.EventType.REMOVE ? e.getLength() : 0;
                    String inserted = "";
                    if (e.getType() == DocumentEvent.EventType.INSERT && e.getLength() > 0) {
                        try { inserted = e.getDocument().getText(offset, e.getLength()); }
                        catch (BadLocationException ignored) { }
                    }
                    tab.dirtyFlag = true;
                    chip.syncDirtyOnly();

                    if (bridge != null) {
                        final String deltaText = inserted;
                        deltaQueue.submit(() -> {
                            try {
                                BackendBridge.EditorAnalysis analysis = bridge.editorDelta(tab.path, rev, offset, deletedLen, deltaText).join();
                                SwingUtilities.invokeLater(() -> {
                                    if (activeTab == tab && tab.docVersion.get() == analysis.revision()) {
                                        applyRustAnalysis(tab, analysis);
                                    }
                                });
                            } catch (Exception ignored) { }
                        });
                    } else {
                        diagTimer.restart();
                    }

                    if (e.getType() == DocumentEvent.EventType.INSERT && inserted.length() == 1) {
                        char ch = inserted.charAt(0);
                        if (ch == '.' || ch == '<' || ch == '/' || Character.isLetter(ch)) {
                            pendingCompletionTab = tab;
                            completionTimer.restart();
                        } else if (Character.isDigit(ch) || ch == ' ' || ch == '\n') {
                            completionTimer.stop();
                            if (completionPopup != null && completionPopup.isVisible()) completionPopup.setVisible(false);
                        }
                    } else if (e.getType() == DocumentEvent.EventType.REMOVE) {
                        completionTimer.stop();
                        if (completionPopup != null && completionPopup.isVisible()) completionPopup.setVisible(false);
                    }
                }
                public void insertUpdate(DocumentEvent e) { handleEdit(e); }
                public void removeUpdate(DocumentEvent e) { handleEdit(e); }
                public void changedUpdate(DocumentEvent e) { }
            });
            tab.text.addCaretListener(e -> {
                caretChanged.run();
                updateCurrentLineDiag();
            });
        }
        setActive(tab);
        if (!tab.isImage) {
            tab.text.requestFocusInWindow();
            if (bridge == null) refreshActiveDiagnostics();
        }
    }

    private void wireCodeIntelligence(Tab tab) {
        CodeArea area = tab.text;

        // Only handle active popup navigation, Ctrl+Space, and Alt+Enter.
        // Never intercept normal keys (letters, Enter, Tab, Space, Backspace, brackets, quotes).
        area.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (completionPopup != null && completionPopup.isVisible()) {
                    if (e.getKeyCode() == KeyEvent.VK_DOWN) { completionPopup.moveSelection(1); e.consume(); return; }
                    if (e.getKeyCode() == KeyEvent.VK_UP) { completionPopup.moveSelection(-1); e.consume(); return; }
                    if (e.getKeyCode() == KeyEvent.VK_ENTER || e.getKeyCode() == KeyEvent.VK_TAB) {
                        if (completionPopup.acceptSelected()) e.consume();
                        return;
                    }
                    if (e.getKeyCode() == KeyEvent.VK_ESCAPE) { completionPopup.setVisible(false); e.consume(); return; }
                }

                if (e.isControlDown() && e.getKeyCode() == KeyEvent.VK_SPACE) {
                    dispatchBackgroundCompletion(tab, true);
                    e.consume();
                } else if (e.isAltDown() && e.getKeyCode() == KeyEvent.VK_ENTER) {
                    if (currentLineDiag != null) {
                        applyActiveQuickFix();
                        e.consume();
                    }
                } else if (e.getKeyCode() == KeyEvent.VK_TAB && !e.isShiftDown() && !e.isControlDown() && !e.isAltDown()) {
                    try {
                        int pos = area.getCaretPosition();
                        int lookback = Math.min(12, pos);
                        String tail = area.getText(pos - lookback, lookback);
                        int start = tail.length();
                        while (start > 0 && Character.isLetter(tail.charAt(start - 1))) start--;
                        String word = tail.substring(start);
                        if (Set.of("rnfe", "rnfs", "rns", "useS", "useE", "flist", "exscreen").contains(word)) {
                            RnCodeIntel.CompletionItem tpl = intel.findLiveTemplate(word, word.length(), tab.path);
                            if (tpl != null) {
                                insertCompletion(tab, pos - word.length(), tpl);
                                e.consume();
                            }
                        }
                    } catch (Exception ignored) { }
                }
            }
        });

        javax.swing.Timer hoverTimer = new javax.swing.Timer(320, null);
        hoverTimer.setRepeats(false);
        final Point[] lastHoverPt = new Point[1];
        hoverTimer.addActionListener(evt -> {
            if (lastHoverPt[0] == null || activeTab != tab) return;
            int pos = area.viewToModel2D(lastHoverPt[0]);
            if (pos < 0) return;
            String diagTip = diagnosticAtOffset(tab, pos);
            if (diagTip != null) {
                area.setToolTipText(diagTip);
                return;
            }
            if (bridge != null) {
                long rev = tab.docVersion.get();
                bridge.editorQuickInfo(tab.path, rev, pos).thenAccept(info -> {
                    if (activeTab == tab && tab.docVersion.get() == rev && info != null && !info.display().isBlank()) {
                        String tip = info.docs().isBlank() ? info.display() : info.display() + "\n" + info.docs();
                        SwingUtilities.invokeLater(() -> area.setToolTipText(tip));
                    }
                });
            }
        });

        area.addMouseMotionListener(new MouseMotionAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                area.setCursor(Cursor.getPredefinedCursor(e.isControlDown() ? Cursor.HAND_CURSOR : Cursor.TEXT_CURSOR));
                lastHoverPt[0] = e.getPoint();
                hoverTimer.restart();
            }
        });

        area.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (e.isControlDown() && SwingUtilities.isLeftMouseButton(e)) {
                    int pos = area.viewToModel2D(e.getPoint());
                    if (pos < 0) return;
                    if (bridge != null) {
                        long rev = tab.docVersion.get();
                        bridge.editorDefinition(tab.path, rev, pos).thenAccept(def -> {
                            if (def != null && def.relPath() != null && def.line() > 0 && onGoToDefinition != null) {
                                SwingUtilities.invokeLater(() -> onGoToDefinition.accept(def.relPath(), def.line()));
                            }
                        });
                    } else {
                        RnCodeIntel.DefinitionTarget target = intel.resolveDefinition(area.getText(), pos, tab.path);
                        if (target != null && onGoToDefinition != null) {
                            onGoToDefinition.accept(target.relPath(), target.line());
                        }
                    }
                }
            }
        });
    }

    private void dispatchBackgroundCompletion(Tab tab, boolean immediate) {
        if (tab == null || tab.isImage || activeTab != tab || !tab.text.isFocusOwner()) return;
        final long version = tab.docVersion.get();
        final int pos = tab.text.getCaretPosition();
        final String relPath = tab.path;
        if (bridge != null) {
            CompletableFuture.supplyAsync(() -> {
                try { return bridge.editorCompletions(relPath, version, pos).join(); }
                catch (Exception ex) { return null; }
            }, intelExecutor).thenAccept(resp -> SwingUtilities.invokeLater(() -> {
                if (activeTab != tab || tab.docVersion.get() != version || !tab.text.isFocusOwner()) return;
                if (resp == null || resp.items().isEmpty() || (!immediate && resp.prefix().length() < 2)) {
                    if (completionPopup != null && completionPopup.isVisible()) completionPopup.setVisible(false);
                    return;
                }
                List<RnCodeIntel.CompletionItem> converted = new ArrayList<>();
                for (BackendBridge.EditorCompletionItem it : resp.items()) {
                    RnCodeIntel.Kind kind = switch (it.kind()) {
                        case "C" -> RnCodeIntel.Kind.COMPONENT;
                        case "f" -> RnCodeIntel.Kind.HOOK;
                        case "T" -> RnCodeIntel.Kind.MODULE;
                        case "S" -> RnCodeIntel.Kind.SNIPPET;
                        default -> RnCodeIntel.Kind.PROP;
                    };
                    converted.add(new RnCodeIntel.CompletionItem(
                        it.label(), it.insertText(), it.detail(), it.source(),
                        kind, it.autoImportSymbol(), it.autoImportFrom(), 0
                    ));
                }
                showCompletionPopupAtCaret(tab, resp.replaceStart(), converted);
            }));
            return;
        }
        final String snapshot = tab.text.getText();
        CompletableFuture.supplyAsync(() -> intel.queryAt(snapshot, pos, relPath), intelExecutor)
            .thenAccept(q -> SwingUtilities.invokeLater(() -> {
                if (activeTab != tab || tab.docVersion.get() != version || !tab.text.isFocusOwner()) return;
                if (q == null || q.items().isEmpty() || (!immediate && q.prefix().length() < 2)) {
                    if (completionPopup != null && completionPopup.isVisible()) completionPopup.setVisible(false);
                    return;
                }
                showCompletionPopupAtCaret(tab, q.replaceStart(), q.items());
            }));
    }

    private void showCompletionPopupAtCaret(Tab tab, int replaceStart, List<RnCodeIntel.CompletionItem> items) {
        try {
            if (completionPopup == null) {
                Window owner = SwingUtilities.getWindowAncestor(this);
                completionPopup = new RnCompletionPopup(owner);
            }
            int curCaret = tab.text.getCaretPosition();
            var rect = tab.text.modelToView2D(curCaret);
            if (rect == null) return;
            Point pt = new Point((int) rect.getX(), (int) (rect.getY() + rect.getHeight() + 4));
            SwingUtilities.convertPointToScreen(pt, tab.text);
            completionPopup.showSuggestions(pt, replaceStart, items, item -> insertCompletion(tab, replaceStart, item));
        } catch (Exception ignored) { }
    }

    private void applyRustAnalysis(Tab tab, BackendBridge.EditorAnalysis analysis) {
        if (analysis == null || activeTab != tab || tab.docVersion.get() != analysis.revision()) return;
        List<RnCodeIntel.Diagnostic> diags = new ArrayList<>();
        for (BackendBridge.EditorDiagnostic d : analysis.diagnostics()) {
            diags.add(new RnCodeIntel.Diagnostic(d.line(), d.startOffset(), d.endOffset(), d.isError(), d.message(), d.quickFixLabel(), d.fixImportSymbol(), d.fixImportFrom()));
        }
        applyDiagnostics(tab, diags);
        List<RnCodeIntel.InspectedNode> tree = new ArrayList<>();
        for (BackendBridge.JsxNode n : analysis.treeNodes()) {
            tree.add(new RnCodeIntel.InspectedNode(n.tag(), n.attrs(), n.depth(), n.line()));
        }
        onTreeParsed.accept(tree);
    }

    private void insertCompletion(Tab tab, int replaceStart, RnCodeIntel.CompletionItem item) {
        isProgrammaticLoad = true;
        try {
            var doc = tab.text.getDocument();
            int caret = tab.text.getCaretPosition();
            String raw = item.insertText();
            int marker = raw.indexOf("$0");
            String clean = marker >= 0 ? raw.replace("$0", "") : raw;
            int safeStart = Math.max(0, Math.min(replaceStart, caret));
            int len = Math.max(0, caret - safeStart);
            if (len > 0) doc.remove(safeStart, len);
            doc.insertString(safeStart, clean, null);
            int targetCaret = Math.min(doc.getLength(), safeStart + (marker >= 0 ? marker : clean.length()));
            javax.swing.text.Position pinned = doc.createPosition(targetCaret);
            if (item.autoImportSymbol() != null && item.autoImportFrom() != null) {
                RnCodeIntel.ensureImport(doc, item.autoImportSymbol(), item.autoImportFrom());
            }
            tab.text.setCaretPosition(Math.min(doc.getLength(), pinned.getOffset()));
            long newRev = tab.docVersion.incrementAndGet();
            tab.dirtyFlag = true;
            if (tab.chip != null) tab.chip.syncDirtyOnly();
            tab.text.requestFocusInWindow();
            if (bridge != null) {
                String full = tab.text.getText();
                deltaQueue.submit(() -> {
                    try {
                        BackendBridge.EditorAnalysis analysis = bridge.editorOpen(tab.path, full, newRev).join();
                        SwingUtilities.invokeLater(() -> applyRustAnalysis(tab, analysis));
                    } catch (Exception ignored) { }
                });
            }
        } catch (Exception ignored) {
        } finally {
            isProgrammaticLoad = false;
        }
        if (bridge == null) diagTimer.restart();
    }

    private void refreshActiveDiagnostics() {
        Tab tab = activeTab;
        if (tab == null || tab.isImage) {
            if (lastDiagVisible) {
                lastDiagVisible = false;
                diagBar.setVisible(false);
            }
            return;
        }
        final long version = tab.docVersion.get();
        final String snapshot = tab.text.getText();
        final String relPath = tab.path;
        final boolean dirtyCheck = !snapshot.equals(tab.saved);
        if (tab.dirtyFlag != dirtyCheck) {
            tab.dirtyFlag = dirtyCheck;
            if (tab.chip != null) tab.chip.syncDirtyOnly();
        }
        CompletableFuture.supplyAsync(() -> {
            List<RnCodeIntel.Diagnostic> diags = new ArrayList<>(intel.analyzeQuickDiagnostics(snapshot));
            List<RnCodeIntel.InspectedNode> tree = RnCodeIntel.extractJsxTree(snapshot);
            return new Object[]{ diags, tree };
        }, intelExecutor).thenAccept(res -> SwingUtilities.invokeLater(() -> {
            if (activeTab != tab || tab.docVersion.get() != version) return;
            @SuppressWarnings("unchecked")
            List<RnCodeIntel.Diagnostic> diags = (List<RnCodeIntel.Diagnostic>) res[0];
            @SuppressWarnings("unchecked")
            List<RnCodeIntel.InspectedNode> tree = (List<RnCodeIntel.InspectedNode>) res[1];
            applyDiagnostics(tab, diags);
            onTreeParsed.accept(tree);
            intel.runTypeScriptCheck(relPath).thenAccept(tscDiags -> {
                if (!tscDiags.isEmpty()) {
                    SwingUtilities.invokeLater(() -> {
                        if (activeTab != tab || tab.docVersion.get() != version) return;
                        List<RnCodeIntel.Diagnostic> combined = new ArrayList<>(diags);
                        combined.addAll(tscDiags);
                        applyDiagnostics(tab, combined);
                    });
                }
            });
        }));
    }

    private void applyDiagnostics(Tab tab, List<RnCodeIntel.Diagnostic> diags) {
        tab.diagnostics.clear();
        tab.diagnostics.addAll(diags);
        Highlighter hl = tab.text.getHighlighter();
        for (Object oldTag : tab.highlightTags) hl.removeHighlight(oldTag);
        tab.highlightTags.clear();
        Gutter gutter = tab.scroll.getGutter();
        gutter.removeAllTrackingIcons();
        java.util.Set<Integer> markedLines = new java.util.HashSet<>();
        for (RnCodeIntel.Diagnostic d : diags) {
            try {
                int lnIdx = Math.max(0, Math.min(tab.text.getLineCount() - 1, d.line() - 1));
                int s = d.startOffset();
                int e = d.endOffset();
                if (s < 0 || e <= s) {
                    s = tab.text.getLineStartOffset(lnIdx);
                    e = Math.max(s + 1, tab.text.getLineEndOffset(lnIdx) - 1);
                }
                tab.highlightTags.add(hl.addHighlight(s, e, new SquigglePainter(d.isError() ? NativeCoreTheme.ROSE : NativeCoreTheme.AMBER)));
                if (markedLines.add(lnIdx)) {
                    gutter.addLineTrackingIcon(lnIdx, new DiagGutterIcon(d.isError()), d.message());
                }
            } catch (Exception ignored) { }
        }
        updateCurrentLineDiag();
    }

    private static final class DiagGutterIcon implements Icon {
        private final Color color;
        DiagGutterIcon(boolean isError) {
            this.color = isError ? NativeCoreTheme.ROSE : NativeCoreTheme.AMBER;
        }
        @Override public int getIconWidth() { return 10; }
        @Override public int getIconHeight() { return 10; }
        @Override public void paintIcon(Component c, Graphics graphics, int x, int y) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(color);
            g.fillOval(x + 1, y + 1, 8, 8);
            g.dispose();
        }
    }

    private String diagnosticAtOffset(Tab tab, int pos) {
        try {
            int line = tab.text.getLineOfOffset(pos) + 1;
            for (RnCodeIntel.Diagnostic d : tab.diagnostics) {
                if (d.line() == line) return d.message() + (d.quickFixLabel() != null ? "  [" + d.quickFixLabel() + "]" : "");
            }
        } catch (Exception ignored) { }
        return null;
    }

    private void updateCurrentLineDiag() {
        if (activeTab == null || activeTab.isImage) {
            currentLineDiag = null;
            if (lastDiagVisible) {
                lastDiagVisible = false;
                diagBar.setVisible(false);
            }
            return;
        }
        int line = activeTab.text.getCaretLineNumber() + 1;
        RnCodeIntel.Diagnostic found = null;
        for (RnCodeIntel.Diagnostic d : activeTab.diagnostics) {
            if (d.line() == line) { found = d; break; }
        }
        currentLineDiag = found;
        if (found != null) {
            if (!found.message().equals(lastDiagMsg)) {
                lastDiagMsg = found.message();
                diagMessage.setText(lastDiagMsg);
            }
            boolean hasFix = found.quickFixLabel() != null;
            diagFixBtn.setVisible(hasFix);
            if (hasFix) diagFixBtn.setText(found.quickFixLabel());
            if (!lastDiagVisible) {
                lastDiagVisible = true;
                diagBar.setVisible(true);
            }
        } else if (lastDiagVisible) {
            lastDiagVisible = false;
            lastDiagMsg = "";
            diagBar.setVisible(false);
        }
    }

    private void applyActiveQuickFix() {
        Tab tab = activeTab;
        if (tab == null || currentLineDiag == null) return;
        if (currentLineDiag.fixImportSymbol() != null && currentLineDiag.fixImportFrom() != null) {
            isProgrammaticLoad = true;
            try {
                var doc = tab.text.getDocument();
                javax.swing.text.Position pinned = doc.createPosition(tab.text.getCaretPosition());
                RnCodeIntel.ensureImport(doc, currentLineDiag.fixImportSymbol(), currentLineDiag.fixImportFrom());
                tab.text.setCaretPosition(Math.min(doc.getLength(), pinned.getOffset()));
                long newRev = tab.docVersion.incrementAndGet();
                tab.dirtyFlag = true;
                if (tab.chip != null) tab.chip.syncDirtyOnly();
                if (bridge != null) {
                    String full = tab.text.getText();
                    deltaQueue.submit(() -> {
                        try {
                            BackendBridge.EditorAnalysis analysis = bridge.editorOpen(tab.path, full, newRev).join();
                            SwingUtilities.invokeLater(() -> applyRustAnalysis(tab, analysis));
                        } catch (Exception ignored) { }
                    });
                } else {
                    refreshActiveDiagnostics();
                }
            } catch (Exception ignored) {
            } finally {
                isProgrammaticLoad = false;
            }
        }
    }

    private static final class SquigglePainter implements Highlighter.HighlightPainter {
        private final Color color;
        SquigglePainter(Color color) { this.color = color; }

        @Override public void paint(Graphics graphics, int p0, int p1, Shape bounds, JTextComponent c) {
            try {
                Rectangle r0 = c.modelToView2D(p0).getBounds();
                Rectangle r1 = c.modelToView2D(p1).getBounds();
                Graphics2D g = (Graphics2D) graphics.create();
                g.setColor(color);
                int y = r0.y + r0.height - 2;
                int xEnd = r0.y == r1.y ? r1.x : r0.x + 24;
                for (int x = r0.x; x < xEnd; x += 4) {
                    g.drawLine(x, y, Math.min(x + 2, xEnd), y - 2);
                    g.drawLine(Math.min(x + 2, xEnd), y - 2, Math.min(x + 4, xEnd), y);
                }
                g.dispose();
            } catch (Exception ignored) { }
        }
    }

    public void renamePath(String oldPath, String newPath) {
        Tab tab = tabs.remove(oldPath);
        if (tab == null) return;
        tab.path = newPath;
        tabs.put(newPath, tab);
        body.remove(tab.panel);
        body.add(tab.panel, newPath);
        if (tab.chip != null) { tab.chip.updateIcon(); tab.chip.refreshTitle(); }
        if (activeTab == tab) setActive(tab);
    }

    public void closeByPath(String path) {
        Tab tab = tabs.get(path);
        if (tab != null) forceClose(tab);
    }

    public Tab current() { return activeTab; }

    public void markSaved(Tab tab, String content) {
        tab.saved = content;
        tab.dirtyFlag = false;
        if (tab.chip != null) tab.chip.syncDirtyOnly();
    }

    public void closeCurrent(Component parent) {
        if (activeTab != null) close(activeTab, parent);
    }

    public boolean confirmClose(Component parent) {
        if (List.copyOf(tabs.values()).stream().noneMatch(Tab::dirty)) return true;
        return Overlays.confirm(parent, "Unsaved Changes", "Discard unsaved changes before closing?", "Discard", true);
    }

    private void buildFindBar() {
        findBar.setBackground(NativeCoreTheme.ELEVATED);
        findBar.setPreferredSize(new Dimension(1, 36));
        findBar.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, NativeCoreTheme.HAIRLINE),
            new EmptyBorder(4, 12, 4, 10)
        ));
        JPanel left = new JPanel(new BorderLayout(8, 0));
        left.setOpaque(false);
        left.add(new JLabel(NativeCoreTheme.svg("icons/search.svg", 14, NativeCoreTheme.MUTED)), BorderLayout.WEST);
        findField.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
        findField.setBackground(NativeCoreTheme.ISLAND);
        findField.setForeground(NativeCoreTheme.TEXT);
        findField.setCaretColor(NativeCoreTheme.ACCENT);
        findField.setCursor(Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR));
        findField.setBorder(new EmptyBorder(3, 8, 3, 8));
        findField.setPreferredSize(new Dimension(240, 24));
        findField.putClientProperty("JTextField.placeholderText", "Find in file…");
        findField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { performFind(true, true); }
            public void removeUpdate(DocumentEvent e) { performFind(true, true); }
            public void changedUpdate(DocumentEvent e) { performFind(true, true); }
        });
        findField.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_ESCAPE) closeFindBar();
                else if (e.getKeyCode() == KeyEvent.VK_ENTER) performFind(!e.isShiftDown(), false);
            }
        });
        left.add(findField, BorderLayout.CENTER);
        matchCaseToggle.setFont(NativeCoreTheme.MONO.deriveFont(11.5f));
        matchCaseToggle.setForeground(NativeCoreTheme.MUTED);
        matchCaseToggle.setFocusPainted(false);
        matchCaseToggle.setBorderPainted(false);
        matchCaseToggle.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        matchCaseToggle.addActionListener(e -> {
            matchCaseToggle.setForeground(matchCaseToggle.isSelected() ? NativeCoreTheme.ACCENT : NativeCoreTheme.MUTED);
            performFind(true, true);
        });
        left.add(matchCaseToggle, BorderLayout.EAST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 1));
        right.setOpaque(false);
        findCount.setFont(NativeCoreTheme.UI.deriveFont(11.5f));
        findCount.setForeground(NativeCoreTheme.MUTED);
        right.add(findCount);
        right.add(NativeCoreTheme.pillButton("\u25B2", null, NativeCoreTheme.CANVAS, NativeCoreTheme.ELEVATED_HOVER, NativeCoreTheme.TEXT, NativeCoreTheme.UI, () -> performFind(false, false)));
        right.add(NativeCoreTheme.pillButton("\u25BC", null, NativeCoreTheme.CANVAS, NativeCoreTheme.ELEVATED_HOVER, NativeCoreTheme.TEXT, NativeCoreTheme.UI, () -> performFind(true, false)));
        right.add(NativeCoreTheme.iconButton("icons/close.svg", 12, "Close (Esc)", new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, this::closeFindBar));
        findBar.add(left, BorderLayout.WEST);
        findBar.add(right, BorderLayout.EAST);
        findBar.setVisible(false);
    }

    private void closeFindBar() {
        findBar.setVisible(false);
        if (activeTab != null) {
            SearchEngine.markAll(activeTab.text, new SearchContext(""));
            activeTab.text.requestFocusInWindow();
        }
        revalidate();
    }

    private void performFind(boolean forward, boolean fromStart) {
        if (activeTab == null) return;
        String q = findField.getText();
        if (q.isEmpty()) {
            SearchEngine.markAll(activeTab.text, new SearchContext(""));
            findCount.setText("0 results");
            return;
        }
        SearchContext ctx = new SearchContext(q);
        ctx.setMatchCase(matchCaseToggle.isSelected());
        ctx.setSearchForward(forward);
        ctx.setSearchWrap(true);
        ctx.setMarkAll(true);
        if (fromStart) activeTab.text.setCaretPosition(0);
        SearchResult res = SearchEngine.find(activeTab.text, ctx);
        int count = res.getMarkedCount();
        findCount.setText(count == 0 ? "No results" : count + (count == 1 ? " match" : " matches"));
        findCount.setForeground(count == 0 ? NativeCoreTheme.ROSE : NativeCoreTheme.MUTED);
    }

    private void refreshBreadcrumbs() {
        breadcrumbBar.removeAll();
        if (activeTab == null) { breadcrumbBar.revalidate(); breadcrumbBar.repaint(); return; }
        String[] parts = activeTab.path.replace('\\', '/').split("/");
        breadcrumbBar.add(crumbLabel(workspaceName, null, false));
        StringBuilder acc = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.isEmpty()) continue;
            if (!acc.isEmpty()) acc.append('/');
            acc.append(p);
            JLabel sep = new JLabel(NativeCoreTheme.svg("icons/chevron-right.svg", 10, NativeCoreTheme.GUTTER));
            sep.setBorder(new EmptyBorder(0, 1, 0, 1));
            breadcrumbBar.add(sep);
            breadcrumbBar.add(crumbLabel(p, acc.toString(), i == parts.length - 1));
        }
        breadcrumbBar.revalidate();
        breadcrumbBar.repaint();
    }

    private JLabel crumbLabel(String text, String relPath, boolean isFile) {
        Icon icon = isFile ? NativeCoreTheme.fileIcon(text, false, false) : NativeCoreTheme.svg("icons/folder.svg", 13, NativeCoreTheme.DIM);
        final float[] hover = {0f};
        JLabel lbl = new JLabel(text, icon, SwingConstants.LEFT) {
            @Override protected void paintComponent(Graphics graphics) {
                if (hover[0] > 0.01f) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(NativeCoreTheme.blend(new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, hover[0]));
                    g.fillRoundRect(0, 1, getWidth(), getHeight() - 2, 10, 10);
                    g.dispose();
                }
                super.paintComponent(graphics);
            }
        };
        lbl.setFont(NativeCoreTheme.UI.deriveFont(12.2f));
        lbl.setForeground(isFile ? NativeCoreTheme.TEXT : NativeCoreTheme.DIM);
        lbl.setIconTextGap(5);
        lbl.setBorder(new EmptyBorder(1, 5, 1, 5));
        lbl.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(lbl, p -> hover[0] = p);
        lbl.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) {
                anim.setHovered(true);
                lbl.setForeground(Color.WHITE);
            }
            @Override public void mouseExited(MouseEvent e) {
                anim.setHovered(false);
                lbl.setForeground(isFile ? NativeCoreTheme.TEXT : NativeCoreTheme.DIM);
            }
            @Override public void mouseClicked(MouseEvent e) { showBreadcrumbMenu(lbl, relPath, isFile); }
        });
        return lbl;
    }

    private void showBreadcrumbMenu(Component anchor, String relPath, boolean isFile) {
        if (workspaceRoot == null || !Files.isDirectory(workspaceRoot)) {
            if (relPath != null) onBreadcrumbSelect.accept(relPath);
            return;
        }
        Path targetDir;
        if (relPath == null) {
            targetDir = workspaceRoot;
        } else {
            Path resolved = workspaceRoot.resolve(relPath);
            targetDir = isFile ? resolved.getParent() : resolved;
        }
        if (targetDir == null || !Files.isDirectory(targetDir)) return;

        JPopupMenu menu = new JPopupMenu();
        try (var stream = Files.list(targetDir)) {
            List<Path> entries = stream
                .filter(p -> !Set.of("node_modules", ".git", ".expo", "build", "dist").contains(p.getFileName().toString()))
                .sorted(Comparator.comparing((Path p) -> !Files.isDirectory(p))
                    .thenComparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                .limit(36)
                .toList();
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                boolean dir = Files.isDirectory(entry);
                String rel = workspaceRoot.relativize(entry).toString().replace('\\', '/');
                JMenuItem item = new JMenuItem(name, NativeCoreTheme.fileIcon(name, dir, false));
                if (activeFilePath != null && rel.equalsIgnoreCase(activeFilePath.replace('\\', '/'))) {
                    item.setFont(NativeCoreTheme.UI_SEMIBOLD);
                }
                item.addActionListener(ev -> {
                    if (dir) {
                        onBreadcrumbSelect.accept(rel);
                    } else if (onBreadcrumbOpenFile != null) {
                        onBreadcrumbOpenFile.accept(rel);
                    }
                });
                menu.add(item);
            }
        } catch (Exception ignored) { }

        if (menu.getComponentCount() == 0) {
            JMenuItem empty = new JMenuItem("Empty folder");
            empty.setEnabled(false);
            menu.add(empty);
        }
        menu.show(anchor, 0, anchor.getHeight() + 4);
    }

    private String activeFilePath;

    public String activeFilePath() { return activeFilePath; }

    private void setActive(Tab tab) {
        activeTab = tab;
        activeFilePath = tab == null ? null : tab.path;
        updateEmptyMode();
        refreshBreadcrumbs();
        if (tab != null) {
            bodyCards.show(body, tab.path);
            if (findBar.isVisible()) performFind(true, false);
            if (onTabSelected != null) onTabSelected.accept(activeFilePath);
        }
        tabStrip.revalidate();
        tabStrip.repaint();
        for (Tab t : order) if (t.chip != null) t.chip.repaint();
        caretChanged.run();
        revalidate();
        repaint();
    }

    private void close(Tab tab, Component parent) {
        if (tab.dirty() && !Overlays.confirm(parent, "Unsaved Changes", "Discard unsaved changes to " + tab.path + "?", "Discard", true)) return;
        forceClose(tab);
    }

    private void forceClose(Tab tab) {
        if (bridge != null && !tab.isImage) {
            deltaQueue.submit(() -> { try { bridge.editorClose(tab.path); } catch (Exception ignored) { } });
        }
        int idx = order.indexOf(tab);
        order.remove(tab);
        tabs.remove(tab.path);
        if (tab.chip != null) tabStrip.remove(tab.chip);
        body.remove(tab.panel);
        if (order.isEmpty()) {
            findBar.setVisible(false);
            setActive(null);
        } else if (activeTab == tab) {
            setActive(order.get(Math.max(0, Math.min(idx, order.size() - 1))));
        } else {
            tabStrip.revalidate();
            tabStrip.repaint();
        }
    }

    private void closeOthers(Tab keep) { for (Tab t : List.copyOf(order)) if (t != keep) close(t, this); }
    private void closeAll() { for (Tab t : List.copyOf(order)) close(t, this); }

    private void updateEmptyMode() {
        boolean hasTabs = !order.isEmpty() && activeTab != null;
        topChrome.setVisible(hasTabs);
        if (!hasTabs) bodyCards.show(body, "__empty__");
    }

    private JPanel buildEmptyState() {
        JPanel container = new JPanel(new GridBagLayout());
        container.setBackground(NativeCoreTheme.ISLAND);
        JPanel stack = new JPanel();
        stack.setLayout(new BoxLayout(stack, BoxLayout.Y_AXIS));
        stack.setOpaque(false);

        JLabel logo = new JLabel(new NativeCoreLogo(48));
        logo.setAlignmentX(Component.CENTER_ALIGNMENT);
        stack.add(logo);
        stack.add(Box.createVerticalStrut(12));

        JLabel title = new JLabel("Welcome to NativeCore");
        title.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(18f));
        title.setForeground(NativeCoreTheme.TEXT);
        title.setAlignmentX(Component.CENTER_ALIGNMENT);
        stack.add(title);
        stack.add(Box.createVerticalStrut(4));

        JLabel sub = new JLabel("Native React Native & Expo Workbench");
        sub.setFont(NativeCoreTheme.UI.deriveFont(12.5f));
        sub.setForeground(NativeCoreTheme.DIM);
        sub.setAlignmentX(Component.CENTER_ALIGNMENT);
        stack.add(sub);
        stack.add(Box.createVerticalStrut(18));

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 0));
        buttons.setOpaque(false);
        buttons.add(NativeCoreTheme.pillButton(
            "Open Folder",
            NativeCoreTheme.svg("icons/folder-open.svg", 14, Color.WHITE),
            NativeCoreTheme.ACCENT, NativeCoreTheme.ACCENT_HOVER,
            Color.WHITE, NativeCoreTheme.UI_SEMIBOLD.deriveFont(12.5f),
            () -> openFolderAction.run()
        ));
        buttons.add(NativeCoreTheme.pillButton(
            "New Expo App",
            NativeCoreTheme.svg("icons/package.svg", 14, NativeCoreTheme.EMERALD),
            NativeCoreTheme.ELEVATED, NativeCoreTheme.ELEVATED_HOVER,
            NativeCoreTheme.TEXT, NativeCoreTheme.UI_SEMIBOLD.deriveFont(12.5f),
            () -> newExpoAppAction.run()
        ));
        buttons.add(NativeCoreTheme.pillButton(
            "Clone Git Repo",
            NativeCoreTheme.svg("icons/git-branch.svg", 14, NativeCoreTheme.CYAN),
            NativeCoreTheme.ELEVATED, NativeCoreTheme.ELEVATED_HOVER,
            NativeCoreTheme.TEXT, NativeCoreTheme.UI_SEMIBOLD.deriveFont(12.5f),
            () -> cloneRepoAction.run()
        ));
        buttons.setAlignmentX(Component.CENTER_ALIGNMENT);
        stack.add(buttons);
        stack.add(Box.createVerticalStrut(20));

        JLabel recentTitle = new JLabel("Recent Workspaces");
        recentTitle.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(12f));
        recentTitle.setForeground(NativeCoreTheme.MUTED);
        recentTitle.setAlignmentX(Component.CENTER_ALIGNMENT);
        stack.add(recentTitle);
        stack.add(Box.createVerticalStrut(8));

        recentListPanel.setLayout(new BoxLayout(recentListPanel, BoxLayout.Y_AXIS));
        recentListPanel.setOpaque(false);
        recentListPanel.setMaximumSize(new Dimension(420, 150));
        recentListPanel.setAlignmentX(Component.CENTER_ALIGNMENT);
        stack.add(recentListPanel);

        container.add(stack);
        return container;
    }

    private static JPanel recentRow(String name, String fullPath, Runnable action) {
        final float[] hover = {0f};
        JPanel row = new JPanel(new BorderLayout(12, 0)) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(NativeCoreTheme.blend(NativeCoreTheme.ELEVATED, NativeCoreTheme.ELEVATED_HOVER, hover[0]));
                g.fillRoundRect(0, 0, getWidth(), getHeight(), 14, 14);
                g.dispose();
            }
        };
        row.setOpaque(false);
        row.setBorder(new EmptyBorder(6, 12, 6, 12));
        row.setMaximumSize(new Dimension(420, 32));
        row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(row, p -> hover[0] = p);
        row.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
            @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
            @Override public void mouseClicked(MouseEvent e) { action.run(); }
        });
        JLabel left = new JLabel(name, NativeCoreTheme.svg("icons/folder.svg", 14, NativeCoreTheme.CYAN), SwingConstants.LEFT);
        left.setFont(NativeCoreTheme.UI_SEMIBOLD.deriveFont(12.5f));
        left.setForeground(NativeCoreTheme.TEXT);
        left.setIconTextGap(8);
        row.add(left, BorderLayout.WEST);

        JLabel pathLbl = new JLabel(fullPath);
        pathLbl.setFont(NativeCoreTheme.MONO.deriveFont(11f));
        pathLbl.setForeground(NativeCoreTheme.DIM);
        row.add(pathLbl, BorderLayout.EAST);
        return row;
    }

    private final class TabChip extends JPanel {
        private final Tab tab;
        private final JLabel label;
        private final JButton closeBtn;
        private float hover;
        private boolean closeHovered;

        TabChip(Tab tab) {
            super(new BorderLayout(8, 0));
            this.tab = tab;
            setOpaque(false);
            setPreferredSize(new Dimension(1, 35));
            setBorder(new EmptyBorder(0, 10, 0, 8));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            String fileName = Path.of(tab.path).getFileName().toString();
            label = new JLabel(fileName, NativeCoreTheme.fileIcon(fileName, false, false), SwingConstants.LEFT);
            label.setFont(NativeCoreTheme.UI);
            label.setIconTextGap(7);
            add(label, BorderLayout.CENTER);

            NativeCoreTheme.HoverFade anim = new NativeCoreTheme.HoverFade(this, p -> hover = p);
            closeBtn = new JButton(NativeCoreTheme.svg("icons/close.svg", 12, NativeCoreTheme.ICON_DEFAULT)) {
                @Override protected void paintComponent(Graphics graphics) {
                    if (closeHovered) {
                        Graphics2D g = (Graphics2D) graphics.create();
                        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        g.setColor(NativeCoreTheme.ELEVATED_ACTIVE);
                        g.fillOval(1, 1, getWidth() - 2, getHeight() - 2);
                        g.dispose();
                    }
                    if (hover > 0.05f || closeHovered || activeTab == tab) super.paintComponent(graphics);
                }
            };
            closeBtn.setToolTipText("Close");
            closeBtn.setFocusPainted(false);
            closeBtn.setFocusable(false);
            closeBtn.setBorderPainted(false);
            closeBtn.setContentAreaFilled(false);
            closeBtn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            closeBtn.setPreferredSize(new Dimension(18, 18));
            closeBtn.addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { closeHovered = true; anim.setHovered(true); repaint(); }
                @Override public void mouseExited(MouseEvent e) { closeHovered = false; repaint(); }
            });
            closeBtn.addActionListener(e -> close(tab, EditorIsland.this));
            add(closeBtn, BorderLayout.EAST);

            JPopupMenu menu = new JPopupMenu();
            JMenuItem mClose = new JMenuItem("Close"); mClose.addActionListener(e -> close(tab, EditorIsland.this));
            JMenuItem mOthers = new JMenuItem("Close Others"); mOthers.addActionListener(e -> closeOthers(tab));
            JMenuItem mAll = new JMenuItem("Close All"); mAll.addActionListener(e -> closeAll());
            JMenuItem mCopy = new JMenuItem("Copy Relative Path");
            mCopy.addActionListener(e -> {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(tab.path), null);
                if (SwingUtilities.getWindowAncestor(EditorIsland.this) instanceof JFrame f) Overlays.toast(f, "Copied: " + tab.path, false);
            });
            menu.add(mClose); menu.add(mOthers); menu.add(mAll); menu.addSeparator(); menu.add(mCopy);

            MouseAdapter mouse = new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { anim.setHovered(true); }
                @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
                @Override public void mousePressed(MouseEvent e) { maybePopup(e); }
                @Override public void mouseReleased(MouseEvent e) {
                    if (maybePopup(e)) return;
                    if (SwingUtilities.isMiddleMouseButton(e)) close(tab, EditorIsland.this);
                    else if (SwingUtilities.isLeftMouseButton(e)) setActive(tab);
                }
                private boolean maybePopup(MouseEvent e) {
                    if (!e.isPopupTrigger()) return false;
                    mOthers.setEnabled(order.size() > 1);
                    menu.show(e.getComponent(), e.getX(), e.getY());
                    return true;
                }
            };
            addMouseListener(mouse);
            label.addMouseListener(mouse);
            updateSize();
        }

        private boolean lastDirty;

        void updateIcon() { label.setIcon(NativeCoreTheme.fileIcon(Path.of(tab.path).getFileName().toString(), false, false)); }
        void syncDirtyOnly() {
            boolean nowDirty = tab.dirty();
            if (nowDirty == lastDirty) return;
            lastDirty = nowDirty;
            refreshTitle();
        }
        void refreshTitle() {
            lastDirty = tab.dirty();
            label.setText(Path.of(tab.path).getFileName() + (lastDirty ? " \u25CF" : ""));
            updateSize();
        }

        private void updateSize() {
            FontMetrics fm = label.getFontMetrics(NativeCoreTheme.UI_SEMIBOLD.deriveFont(13f));
            int w = 10 + 18 + 7 + fm.stringWidth(label.getText()) + 8 + 18 + 10;
            setPreferredSize(new Dimension(Math.max(112, w), 35));
            revalidate();
            repaint();
        }

        @Override protected void paintComponent(Graphics graphics) {
            boolean active = activeTab == tab;
            Font targetFont = active ? NativeCoreTheme.UI_SEMIBOLD.deriveFont(13f) : NativeCoreTheme.UI.deriveFont(13f);
            if (!targetFont.equals(label.getFont())) label.setFont(targetFont);
            label.setForeground(active ? Color.WHITE : NativeCoreTheme.ICON_DEFAULT);
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int pillY = (getHeight() - 26) / 2;
            if (active) {
                g.setColor(NativeCoreTheme.TAB_ACTIVE_BG);
                g.fillRoundRect(1, pillY, getWidth() - 2, 26, 16, 16);
                g.setColor(NativeCoreTheme.ACCENT);
                g.fill(new java.awt.geom.Rectangle2D.Float(8, pillY + 23.5f, Math.max(0, getWidth() - 16), 2.5f));
            } else if (hover > 0.01f) {
                g.setColor(NativeCoreTheme.blend(new Color(0, 0, 0, 0), NativeCoreTheme.ELEVATED_HOVER, hover));
                g.fillRoundRect(1, pillY, getWidth() - 2, 26, 10, 10);
            } else {
                int idx = order.indexOf(tab);
                boolean prevSelected = idx > 0 && order.get(idx - 1) == activeTab;
                if (idx > 0 && !prevSelected) {
                    g.setColor(NativeCoreTheme.HAIRLINE);
                    g.fillRect(0, pillY + 5, 1, 16);
                }
            }
            g.dispose();
        }
    }
}
