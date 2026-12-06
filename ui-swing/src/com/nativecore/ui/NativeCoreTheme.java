package com.nativecore.ui;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.IntelliJTheme;
import com.formdev.flatlaf.extras.FlatSVGIcon;
import com.formdev.flatlaf.json.Json;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.Style;
import org.fife.ui.rsyntaxtextarea.SyntaxScheme;
import org.fife.ui.rsyntaxtextarea.Token;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** NativeCore surface tokens, typography, syntax palette, and shared controls. */
public final class NativeCoreTheme {
    private static final ThemeBundle ISLANDS_THEME = loadOfficialIslandsTheme();
    private static final Map<String, Color> EDITOR_SCHEME = loadEditorScheme();

    // Named values from ManyIslandsDark.theme.json, without replacement palette values.
    public static final Color CANVAS = token("main-window-bg");
    public static final Color ISLAND = token("tool-window-bg");
    public static final Color CODE = token("editor-bg");
    public static final Color ISLAND_BORDER = uiColor("Island", "borderColor");
    public static final Color ISLAND_SHEEN = ISLAND;
    public static final Color ELEVATED = token("control-bg-raised");
    public static final Color PILL_BG = token("control-bg-small");
    public static final Color PILL_BORDER = token("control-border");
    public static final Color ELEVATED_HOVER = token("toolbar-bg-hovered");
    public static final Color ELEVATED_ACTIVE = token("toolbar-bg-pressed");
    public static final Color STRIP_ACTIVE = token("toolbar-selected-bg-active");
    public static final Color HAIRLINE = token("tool-window-border");
    public static final Color ACCENT = token("accent-brand-bg");
    public static final Color TOOL_SELECTED_BG = token("toolbar-selected-bg-active");
    public static final Color FOCUS_BLUE = token("control-brand-border");
    public static final Color ACCENT_HOVER = token("toolbar-selected-bg-hovered");
    public static final Color EXPUI_GREEN = token("green-90");
    public static final Color CYAN = schemeColor("DEFAULT_NUMBER");
    public static final Color EMERALD = token("text-success");
    public static final Color AMBER = token("text-warning");
    public static final Color ROSE = token("text-error");
    public static final Color META_GRAY = token("text-muted");
    public static final Color INACTIVE_SEL = token("selection-bg-inactive");
    public static final Color SELECTION_BG = token("selection-bg-active");
    public static final Color SELECTION_FG = token("text-default");
    public static final Color TEXT = token("text-default");
    public static final Color CODE_TEXT = token("editor-text");
    public static final Color ICON_DEFAULT = token("icon-default-stroke");
    public static final Color ICON_ACTIVE = token("icon-over-accent");
    public static final Color MUTED = token("text-muted");
    public static final Color DIM = token("text-secondary");
    public static final Color GUTTER = schemeColor("LINE_NUMBERS_COLOR");
    public static final Color GUTTER_ACTIVE = schemeColor("LINE_NUMBER_ON_CARET_ROW_COLOR");
    public static final Color ACTIVE_LINE = schemeColor("CARET_ROW_COLOR");
    public static final Color INDENT_GUIDE = schemeColor("INDENT_GUIDE");
    public static final Color TAB_ACTIVE_BG = token("tab-selected-bg-active");
    public static final Color TAB_INACTIVE_BG = token("tab-selected-bg-inactive");
    public static final Color TAB_INACTIVE_BORDER = token("tab-selected-border-inactive");

    public static final Color SYN_KEYWORD = schemeColor("DEFAULT_KEYWORD");
    public static final Color SYN_STRING = schemeColor("DEFAULT_STRING");
    public static final Color SYN_FUNCTION = schemeColor("DEFAULT_FUNCTION_DECLARATION");
    public static final Color SYN_TYPE = schemeColor("DEFAULT_CLASS_REFERENCE");
    public static final Color SYN_TAG = schemeColor("DEFAULT_TAG");
    public static final Color SYN_COMMENT = schemeColor("DEFAULT_LINE_COMMENT");
    public static final Color SYN_NUMBER = schemeColor("DEFAULT_NUMBER");
    public static final Color SYN_CONSTANT = schemeColor("DEFAULT_CONSTANT");

    public static final int OUTER_PADDING = uiInt("Island", "borderWidth");
    public static final int ISLAND_GAP = uiInt("Island", "borderWidth");
    public static final int ISLAND_RADIUS = uiInt("Island", "arc") / 2;
    public static final int TOOL_STRIP_WIDTH = uiSize("StripeToolbar.Button", "size").width;

    public static Font UI;
    public static Font UI_SEMIBOLD;
    public static Font MONO;

    private static volatile boolean windowFocused = true;

    private NativeCoreTheme() { }

    public static Color color(String hex) {
        return Color.decode(hex);
    }

    public static boolean isWindowFocused() {
        return windowFocused;
    }

    public static void setWindowFocused(boolean focused) {
        windowFocused = focused;
    }

    public static boolean isFocusWithin(Component root) {
        if (root == null) return false;
        Component owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        return owner != null && (owner == root || SwingUtilities.isDescendingFrom(owner, root));
    }

    public static Color blend(Color a, Color b, float t) {
        float c = Math.max(0f, Math.min(1f, t));
        return new Color(
            Math.round(a.getRed() + (b.getRed() - a.getRed()) * c),
            Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * c),
            Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * c),
            Math.round(a.getAlpha() + (b.getAlpha() - a.getAlpha()) * c)
        );
    }

    public static void install() {
        System.setProperty("awt.useSystemAAFontSettings", "on");
        System.setProperty("swing.aatext", "true");

        initializeFonts();

        boolean installed = false;
        if (ISLANDS_THEME.flatLafJson.length > 0) {
            try {
                installed = IntelliJTheme.setup(new ByteArrayInputStream(ISLANDS_THEME.flatLafJson));
            } catch (Exception ignored) {
                installed = false;
            }
        }
        if (!installed) {
            FlatDarkLaf.setup();
        }

        UIManager.put("defaultFont", UI);
        UIManager.put("MainWindow.background", CANVAS);
        UIManager.put("Panel.background", CANVAS);
        UIManager.put("ToolWindow.background", ISLAND);
        UIManager.put("Editor.background", CODE);
        UIManager.put("TitlePane.background", CANVAS);
        UIManager.put("TitlePane.inactiveBackground", CANVAS);
        UIManager.put("TitlePane.foreground", TEXT);
        UIManager.put("TitlePane.inactiveForeground", MUTED);

        UIManager.put("Button.arc", 8);
        UIManager.put("Component.arc", 8);
        UIManager.put("TextComponent.arc", 8);
        UIManager.put("Button.borderWidth", 0);
        UIManager.put("Component.borderWidth", 0);
        UIManager.put("Component.focusWidth", 1);
        UIManager.put("Component.focusColor", ACCENT);
        UIManager.put("Component.borderColor", ISLAND_BORDER);
        UIManager.put("Component.focusedBorderColor", ACCENT);
        UIManager.put("Component.innerFocusWidth", 0);
        UIManager.put("Button.focusWidth", 0);
        UIManager.put("ToggleButton.focusWidth", 0);

        UIManager.put("Button.focus", new Color(0, 0, 0, 0));
        UIManager.put("ToggleButton.focus", new Color(0, 0, 0, 0));
        UIManager.put("TabbedPane.focus", new Color(0, 0, 0, 0));
        UIManager.put("Tree.drawDashedFocusIndicator", false);

        UIManager.put("PopupMenu.background", ELEVATED);
        UIManager.put("PopupMenu.borderColor", ELEVATED_ACTIVE);
        UIManager.put("PopupMenu.borderInsets", new Insets(5, 5, 5, 5));
        UIManager.put("MenuItem.background", ELEVATED);
        UIManager.put("MenuItem.foreground", TEXT);
        UIManager.put("MenuItem.selectionBackground", ELEVATED_HOVER);
        UIManager.put("MenuItem.selectionForeground", Color.WHITE);
        UIManager.put("MenuItem.selectionArc", 6);
        UIManager.put("Separator.foreground", ELEVATED_ACTIVE);

        UIManager.put("Button.background", ELEVATED);
        UIManager.put("Button.hoverBackground", token("control-bg-small"));
        UIManager.put("Button.foreground", TEXT);
        UIManager.put("Button.toolbar.hoverBackground", ELEVATED_HOVER);
        UIManager.put("Button.toolbar.pressedBackground", ELEVATED_ACTIVE);
        UIManager.put("TextField.background", token("control-bg"));
        UIManager.put("TextField.foreground", TEXT);
        UIManager.put("TextField.caretForeground", ACCENT);
        UIManager.put("TextField.margin", new Insets(6, 9, 6, 9));
        UIManager.put("ComboBox.background", token("control-bg"));
        UIManager.put("ComboBox.foreground", TEXT);
        UIManager.put("ComboBox.buttonBackground", ELEVATED);
        UIManager.put("Spinner.background", ELEVATED);
        UIManager.put("CheckBox.foreground", TEXT);
        UIManager.put("TabbedPane.background", ISLAND);
        UIManager.put("TabbedPane.selectedBackground", ELEVATED);
        UIManager.put("TabbedPane.underlineColor", ACCENT);
        UIManager.put("TabbedPane.hasFullBorder", false);
        UIManager.put("TabbedPane.showTabSeparators", false);

        UIManager.put("Tree.background", ISLAND);
        UIManager.put("Tree.foreground", TEXT);
        UIManager.put("Tree.rowHeight", uiInt("Tree", "rowHeight"));
        UIManager.put("Tree.leftChildIndent", 8);
        UIManager.put("Tree.rightChildIndent", 8);
        UIManager.put("Tree.wideSelection", true);
        UIManager.put("Tree.repaintWholeRow", true);
        UIManager.put("Tree.hoverBackground", ELEVATED_HOVER);
        UIManager.put("Tree.selectionArc", 6);
        UIManager.put("Tree.selectionBackground", SELECTION_BG);
        UIManager.put("Tree.selectionForeground", SELECTION_FG);
        UIManager.put("Tree.selectionInactiveBackground", INACTIVE_SEL);
        UIManager.put("Tree.selectionInactiveForeground", SELECTION_FG);
        UIManager.put("List.selectionBackground", SELECTION_BG);
        UIManager.put("List.selectionForeground", SELECTION_FG);
        UIManager.put("Tree.collapsedIcon", svg("icons/chevron-right.svg", 12, MUTED));
        UIManager.put("Tree.expandedIcon", svg("icons/chevron-down.svg", 12, MUTED));

        UIManager.put("ScrollBar.width", 8);
        UIManager.put("ScrollBar.track", new Color(0, 0, 0, 0));
        UIManager.put("ScrollBar.thumb", token("gray-50"));
        UIManager.put("ScrollBar.hoverThumbColor", token("gray-60"));
        UIManager.put("ScrollBar.pressedThumbColor", token("gray-70"));
        UIManager.put("ScrollBar.thumbArc", 999);
        UIManager.put("ScrollBar.thumbInsets", new Insets(2, 2, 2, 2));
        UIManager.put("ScrollBar.showButtons", false);

        UIManager.put("ToolTip.background", ELEVATED);
        UIManager.put("ToolTip.foreground", TEXT);
        UIManager.put("ToolTip.border", BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(ELEVATED_ACTIVE, 1, true),
            new EmptyBorder(4, 8, 4, 8)
        ));
    }

    /** Initializes shared NativeCore tool-window typography without replacing the platform Look and Feel. */
    public static synchronized void initializeFonts() {
        if (UI != null) return;
        Font inter = loadBundledFont("/fonts/Inter-Regular.ttf", Font.SANS_SERIF, 13f);
        Font mono = loadBundledFont("/fonts/JetBrainsMono-Regular.ttf", Font.MONOSPACED, 13f);
        UI = inter.deriveFont(Font.PLAIN, 13f);
        UI_SEMIBOLD = inter.deriveFont(Font.BOLD, 13f);
        MONO = mono.deriveFont(Font.PLAIN, 13f);
    }

    private record ThemeBundle(Map<String, String> colors, Map<String, Object> ui, byte[] flatLafJson) { }

    static Map<?, ?> islandsSection(String key) {
        return ISLANDS_THEME.ui.get(key) instanceof Map<?, ?> section ? section : Map.of();
    }

    public static Color token(String key) {
        String value = ISLANDS_THEME.colors.get(key);
        if (value == null) throw new IllegalStateException("Missing upstream color token: " + key);
        return parseColor(value);
    }

    public static Color uiColor(String section, String key) {
        Object value = islandsSection(section).get(key);
        if (!(value instanceof String hex)) throw new IllegalStateException("Missing upstream UI color: " + section + "." + key);
        return parseColor(hex);
    }

    public static int uiInt(String section, String key) {
        Object value = islandsSection(section).get(key);
        if (value == null) throw new IllegalStateException("Missing upstream UI metric: " + section + "." + key);
        return Integer.parseInt(value.toString());
    }

    static float uiFloat(String section, String key) {
        Object value = islandsSection(section).get(key);
        if (value == null) throw new IllegalStateException("Missing upstream UI metric: " + section + "." + key);
        return Float.parseFloat(value.toString());
    }

    static Dimension uiSize(String section, String key) {
        String[] values = String.valueOf(islandsSection(section).get(key)).split(",");
        return new Dimension(Integer.parseInt(values[0].strip()), Integer.parseInt(values[1].strip()));
    }

    private static Color parseColor(String value) {
        // IntelliJ theme resources encode alpha as the final byte: #RRGGBBAA.
        if (value.length() == 9) {
            long rgba = Long.parseLong(value.substring(1), 16);
            return new Color((int) (rgba >>> 24), (int) (rgba >>> 16) & 255,
                (int) (rgba >>> 8) & 255, (int) rgba & 255);
        }
        return Color.decode(value);
    }

    private static Color schemeColor(String key) {
        Color value = EDITOR_SCHEME.get(key);
        if (value == null) throw new IllegalStateException("Missing upstream editor scheme color: " + key);
        return value;
    }

    private static Map<String, Color> loadEditorScheme() {
        try (InputStream stream = NativeCoreTheme.class.getResourceAsStream("/themes/IslandSchemeDark.xml")) {
            if (stream == null) throw new IllegalStateException("Editor scheme resource is missing");
            var factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var document = factory.newDocumentBuilder().parse(stream);
            Map<String, Color> values = new LinkedHashMap<>();
            var options = document.getElementsByTagName("option");
            for (int i = 0; i < options.getLength(); i++) {
                var option = (org.w3c.dom.Element) options.item(i);
                String name = option.getAttribute("name");
                String hex = option.getAttribute("value");
                if (hex.matches("[0-9a-fA-F]{6}")) values.put(name, Color.decode("#" + hex));
                if (name.startsWith("DEFAULT_")) {
                    var attributes = option.getElementsByTagName("option");
                    for (int j = 0; j < attributes.getLength(); j++) {
                        var attribute = (org.w3c.dom.Element) attributes.item(j);
                        if ("FOREGROUND".equals(attribute.getAttribute("name"))) {
                            values.put(name, Color.decode("#" + attribute.getAttribute("value")));
                        }
                    }
                }
            }
            return values;
        } catch (Exception exception) {
            throw new IllegalStateException("Cannot load the upstream Islands editor scheme", exception);
        }
    }

    @SuppressWarnings("unchecked")
    private static ThemeBundle loadOfficialIslandsTheme() {
        try {
            List<String> paths = List.of(
                "/themes/darcula.theme.json",
                "/themes/expUI_dark.theme.json",
                "/themes/ManyIslandsDark.theme.json"
            );
            Map<String, String> rawColors = new LinkedHashMap<>();
            Map<String, Object> mergedUi = new LinkedHashMap<>();
            for (String path : paths) {
                Map<String, Object> root = parseThemeResource(path);
                if (root == null) continue;
                Object c = root.get("colors");
                if (c instanceof Map<?, ?> cm) {
                    cm.forEach((k, v) -> {
                        if (v != null) rawColors.put(String.valueOf(k), String.valueOf(v));
                    });
                }
                Object u = root.get("ui");
                if (!"/themes/darcula.theme.json".equals(path) && u instanceof Map<?, ?> um) {
                    deepMergeUi(mergedUi, (Map<String, Object>) um);
                }
            }
            Map<String, String> resolved = new LinkedHashMap<>();
            rawColors.forEach((k, v) -> resolved.put(k, resolveColorAlias(v, rawColors)));
            resolved.putIfAbsent("white", "#FFFFFF");
            resolved.putIfAbsent("black", "#000000");
            resolved.putIfAbsent("transparent", "#00000000");
            resolved.put("panel", resolved.getOrDefault("main-window-bg", "#26282C"));
            replaceColorAliases(mergedUi, resolved);

            Map<String, Object> flatLafTheme = new LinkedHashMap<>();
            flatLafTheme.put("name", "Islands Dark");
            flatLafTheme.put("dark", true);
            flatLafTheme.put("author", "JetBrains");
            flatLafTheme.put("colors", resolved);
            flatLafTheme.put("ui", mergedUi);
            byte[] jsonBytes = toJson(flatLafTheme).getBytes(StandardCharsets.UTF_8);
            return new ThemeBundle(resolved, mergedUi, jsonBytes);
        } catch (Exception ignored) {
            return new ThemeBundle(Map.of(), Map.of(), new byte[0]);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> parseThemeResource(String path) {
        try (InputStream is = NativeCoreTheme.class.getResourceAsStream(path)) {
            if (is == null) return null;
            Object parsed = Json.parse(new InputStreamReader(is, StandardCharsets.UTF_8));
            return parsed instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String resolveColorAlias(String value, Map<String, String> colors) {
        String cur = value;
        Set<String> visited = new HashSet<>();
        while (cur != null && !cur.startsWith("#") && colors.containsKey(cur) && visited.add(cur)) {
            cur = colors.get(cur);
        }
        if ("white".equals(cur)) return "#FFFFFF";
        if ("black".equals(cur)) return "#000000";
        if ("transparent".equals(cur)) return "#00000000";
        if ("panel".equals(cur)) return resolveColorAlias(colors.getOrDefault("main-window-bg", "#26282C"), colors);
        return cur != null && cur.startsWith("#") ? cur : value;
    }

    @SuppressWarnings("unchecked")
    private static void deepMergeUi(Map<String, Object> dst, Map<String, Object> src) {
        for (Map.Entry<String, Object> entry : src.entrySet()) {
            String key = entry.getKey();
            Object val = entry.getValue();
            if ("alt".equals(key)) continue;
            if (val instanceof Map<?, ?> sm && dst.get(key) instanceof Map<?, ?> dm) {
                deepMergeUi((Map<String, Object>) dm, (Map<String, Object>) sm);
            } else if (val instanceof Map<?, ?> sm) {
                Map<String, Object> copy = new LinkedHashMap<>();
                deepMergeUi(copy, (Map<String, Object>) sm);
                dst.put(key, copy);
            } else {
                dst.put(key, val);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void replaceColorAliases(Map<String, Object> map, Map<String, String> colors) {
        var it = map.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Object> entry = it.next();
            String k = entry.getKey();
            Object v = entry.getValue();
            if ("UI".equals(k) || k.endsWith("UI")) {
                it.remove();
            } else if (v instanceof Map<?, ?> sub) {
                replaceColorAliases((Map<String, Object>) sub, colors);
                if (sub.isEmpty()) it.remove();
            } else if (v instanceof String s) {
                if (s.startsWith("com.intellij.") || s.startsWith("javax.swing.plaf.")) {
                    it.remove();
                } else {
                    entry.setValue(resolveColorAlias(s, colors));
                }
            }
        }
    }

    private static String toJson(Object obj) {
        if (obj == null) return "null";
        if (obj instanceof Boolean || obj instanceof Number) return obj.toString();
        if (obj instanceof String s) {
            return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }
        if (obj instanceof List<?> list) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(toJson(list.get(i)));
            }
            return sb.append(']').toString();
        }
        if (obj instanceof Map<?, ?> map) {
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(toJson(String.valueOf(e.getKey()))).append(':').append(toJson(e.getValue()));
            }
            return sb.append('}').toString();
        }
        return toJson(String.valueOf(obj));
    }

    private static Font loadBundledFont(String resourcePath, String fallbackFamily, float size) {
        try (InputStream stream = NativeCoreTheme.class.getResourceAsStream(resourcePath)) {
            if (stream != null) {
                Font loaded = Font.createFont(Font.TRUETYPE_FONT, stream).deriveFont(size);
                GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(loaded);
                return loaded;
            }
        } catch (Exception ignored) { }
        return new Font(fallbackFamily, Font.PLAIN, (int) size);
    }

    public static void applySyntaxTheme(RSyntaxTextArea text) {
        SyntaxScheme scheme = (SyntaxScheme) text.getSyntaxScheme().clone();
        setStyle(scheme, Token.RESERVED_WORD, SYN_KEYWORD);
        setStyle(scheme, Token.RESERVED_WORD_2, SYN_KEYWORD);
        setStyle(scheme, Token.DATA_TYPE, SYN_TYPE);
        setStyle(scheme, Token.LITERAL_BOOLEAN, SYN_KEYWORD);
        setStyle(scheme, Token.LITERAL_STRING_DOUBLE_QUOTE, SYN_STRING);
        setStyle(scheme, Token.LITERAL_CHAR, SYN_STRING);
        setStyle(scheme, Token.LITERAL_BACKQUOTE, SYN_STRING);
        setStyle(scheme, Token.LITERAL_NUMBER_DECIMAL_INT, SYN_NUMBER);
        setStyle(scheme, Token.LITERAL_NUMBER_FLOAT, SYN_NUMBER);
        setStyle(scheme, Token.LITERAL_NUMBER_HEXADECIMAL, SYN_NUMBER);
        setStyle(scheme, Token.FUNCTION, CODE_TEXT);
        setStyle(scheme, Token.VARIABLE, SYN_CONSTANT);
        setStyle(scheme, Token.ANNOTATION, SYN_TAG);
        setStyle(scheme, Token.MARKUP_TAG_NAME, SYN_TAG);
        setStyle(scheme, Token.MARKUP_TAG_ATTRIBUTE, CODE_TEXT);
        setStyle(scheme, Token.MARKUP_TAG_ATTRIBUTE_VALUE, SYN_STRING);
        setStyle(scheme, Token.MARKUP_TAG_DELIMITER, SYN_TAG);
        setStyle(scheme, Token.COMMENT_EOL, SYN_COMMENT);
        setStyle(scheme, Token.COMMENT_MULTILINE, SYN_COMMENT);
        setStyle(scheme, Token.COMMENT_DOCUMENTATION, SYN_COMMENT);
        setStyle(scheme, Token.IDENTIFIER, CODE_TEXT);
        setStyle(scheme, Token.OPERATOR, CODE_TEXT);
        setStyle(scheme, Token.SEPARATOR, CODE_TEXT);
        text.setSyntaxScheme(scheme);

        text.setFont(MONO);
        text.setBackground(CODE);
        text.setForeground(CODE_TEXT);
        text.setCaretColor(schemeColor("CARET_COLOR"));
        text.setSelectionColor(SELECTION_BG);
        text.setCurrentLineHighlightColor(ACTIVE_LINE);
        text.setHighlightCurrentLine(true);
        text.setBorder(BorderFactory.createEmptyBorder());
        text.setMarginLineEnabled(false);
        text.setMarginLinePosition(9999);
        text.setMarginLineColor(new Color(0, 0, 0, 0));
        text.setPaintTabLines(false);
        text.setMatchedBracketBGColor(token("feedback-brand-bg"));
        text.setMatchedBracketBorderColor(ACCENT);
    }

    private static void setStyle(SyntaxScheme scheme, int type, Color fg) {
        Style s = scheme.getStyle(type);
        if (s != null) {
            s.foreground = fg;
            s.background = null;
        }
    }

    public static void styleScrollPane(JScrollPane scroll) {
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setBackground(ISLAND);
        scroll.getVerticalScrollBar().setOpaque(false);
        scroll.getHorizontalScrollBar().setOpaque(false);
    }

    public static FlatSVGIcon svg(String resource, int size, Color tint) {
        FlatSVGIcon icon = new FlatSVGIcon(resource, size, size);
        if (tint != null) {
            icon.setColorFilter(new FlatSVGIcon.ColorFilter(c -> tint));
        }
        return icon;
    }

    public static Icon fileIcon(String name, boolean directory, boolean expanded) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (directory) {
            return svg(expanded ? "icons/folder-open.svg" : "icons/folder.svg", 16, ICON_DEFAULT);
        }
        if (lower.equals("package.json")) return svg("icons/package.svg", 16, null);
        if (lower.equals("app.json") || lower.equals("app.config.js") || lower.equals("app.config.ts")) {
            return svg("icons/file-json.svg", 16, null);
        }
        if (lower.endsWith(".tsx") || lower.endsWith(".jsx")) return svg("icons/file-tsx.svg", 16, null);
        if (lower.endsWith(".ts")) return svg("icons/file-ts.svg", 16, null);
        if (lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".cjs")) return svg("icons/file-js.svg", 16, null);
        if (lower.endsWith(".json")) return svg("icons/file-json.svg", 16, null);
        if (lower.endsWith(".css") || lower.endsWith(".scss")) return svg("icons/file-css.svg", 16, null);
        if (lower.endsWith(".md") || lower.endsWith(".mdx")) return svg("icons/file-md.svg", 16, null);
        if (lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".svg") || lower.endsWith(".webp")) {
            return svg("icons/file-image.svg", 16, null);
        }
        return svg("icons/file-generic.svg", 16, ICON_DEFAULT);
    }

    public static final class HoverFade {
        private float progress;
        private float target;
        private final Timer timer;

        public HoverFade(Component c, Consumer<Float> onStep) {
            timer = new Timer(16, e -> {
                float delta = target - progress;
                if (Math.abs(delta) <= 0.16f) {
                    progress = target;
                    ((Timer) e.getSource()).stop();
                } else {
                    progress += Math.signum(delta) * 0.16f;
                }
                onStep.accept(progress);
                c.repaint();
            });
        }

        public void setHovered(boolean hovered) {
            target = hovered ? 1f : 0f;
            if (!timer.isRunning()) timer.start();
        }
    }

    public static JButton iconButton(String resource, int size, String tooltip, Color restBg, Color hoverBg, Runnable action) {
        return iconButton(resource, size, tooltip, restBg, hoverBg, ICON_DEFAULT, ICON_ACTIVE, action);
    }

    public static JButton iconButton(String resource, int size, String tooltip, Color restBg, Color hoverBg,
                                     Color iconColor, Color hoverIconColor, Runnable action) {
        FlatSVGIcon normal = svg(resource, size, iconColor);
        FlatSVGIcon active = svg(resource, size, hoverIconColor);
        final float[] hover = {0f};
        JButton btn = new JButton(normal) {
            @Override protected void paintComponent(Graphics graphics) {
                Color bg = blend(restBg, hoverBg, hover[0]);
                if (bg.getAlpha() > 0) {
                    Graphics2D g = (Graphics2D) graphics.create();
                    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g.setColor(bg);
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                    g.dispose();
                }
                super.paintComponent(graphics);
                paintKeyboardFocus(this, graphics);
            }
        };
        HoverFade anim = new HoverFade(btn, p -> {
            hover[0] = p;
            btn.setIcon(p > 0.5f && btn.isEnabled() ? active : normal);
        });
        btn.setToolTipText(tooltip);
        btn.setFocusPainted(false);
        btn.setFocusable(true);
        btn.setBorderPainted(false);
        btn.setContentAreaFilled(false);
        btn.setOpaque(false);
        btn.setPreferredSize(new Dimension(28, 28));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { if (btn.isEnabled()) anim.setHovered(true); }
            @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
        });
        btn.addActionListener(e -> action.run());
        return btn;
    }

    public static JButton pillButton(String text, Icon icon, Color bg, Color hoverBg, Color fg, Font font, Runnable action) {
        final float[] hover = {0f};
        JButton btn = new JButton(text, icon) {
            @Override protected void paintComponent(Graphics graphics) {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color fill = isEnabled()
                    ? blend(bg, hoverBg, hover[0])
                    : new Color(bg.getRed(), bg.getGreen(), bg.getBlue(), Math.min(255, Math.max(0, (int) (bg.getAlpha() * 0.6))));
                if (fill.getAlpha() > 0) {
                    g.setColor(fill);
                    g.fillRoundRect(0, 0, getWidth(), getHeight(), 14, 14);
                }
                g.dispose();
                super.paintComponent(graphics);
                paintKeyboardFocus(this, graphics);
            }
        };
        HoverFade anim = new HoverFade(btn, p -> hover[0] = p);
        btn.addMouseListener(new MouseAdapter() {
            @Override public void mouseEntered(MouseEvent e) { if (btn.isEnabled()) anim.setHovered(true); }
            @Override public void mouseExited(MouseEvent e) { anim.setHovered(false); }
        });
        btn.setFont(font);
        btn.setForeground(fg);
        btn.setIconTextGap(7);
        btn.setFocusPainted(false);
        btn.setFocusable(true);
        btn.setBorderPainted(false);
        btn.setContentAreaFilled(false);
        btn.setOpaque(false);
        btn.setBorder(new EmptyBorder(0, 11, 0, 11));
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        int w = btn.getPreferredSize().width;
        btn.setPreferredSize(new Dimension(w, 28));
        btn.addActionListener(e -> action.run());
        return btn;
    }

    private static void paintKeyboardFocus(JComponent control, Graphics graphics) {
        if (!control.hasFocus()) return;
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(FOCUS_BLUE);
        g.drawRoundRect(1, 1, control.getWidth() - 3, control.getHeight() - 3, 10, 10);
        g.dispose();
    }
}
