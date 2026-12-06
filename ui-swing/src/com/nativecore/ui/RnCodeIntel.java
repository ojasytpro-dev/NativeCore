package com.nativecore.ui;

import javax.swing.text.Document;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * React Native, Expo, NativeWind, and TypeScript Code Intelligence Engine.
 * Combines instantaneous React Native / Expo AST completion, live template expansion,
 * workspace symbol indexing, auto-import injection, Go-to-Definition, and TypeScript CLI diagnostics.
 */
public final class RnCodeIntel {
    public enum Kind { COMPONENT, HOOK, PROP, STYLE, SNIPPET, MODULE }

    public record CompletionItem(
        String label,
        String insertText,
        String detail,
        String sourceModule,
        Kind kind,
        String autoImportSymbol,
        String autoImportFrom,
        int cursorBackOffset
    ) { }

    public record Diagnostic(
        int line,
        int startOffset,
        int endOffset,
        boolean isError,
        String message,
        String quickFixLabel,
        String fixImportSymbol,
        String fixImportFrom
    ) { }

    public record DefinitionTarget(String relPath, int line) { }

    public record CompletionQuery(String prefix, int replaceStart, List<CompletionItem> items) { }

    private static final Pattern IMPORT_LINE = Pattern.compile("^\\s*import\\s+.*$");
    private static final Pattern EXPORT_SYMBOL = Pattern.compile("export\\s+(?:default\\s+)?(?:function|const|class|type|interface)\\s+([A-Za-z_][A-Za-z0-9_]*)");

    private static final List<CompletionItem> RN_COMPONENTS = List.of(
        comp("View", "react-native", "Layout container (ViewProps)", "<View>$0</View>"),
        comp("Text", "react-native", "Text display (TextProps)", "<Text>$0</Text>"),
        comp("Pressable", "react-native", "Touch handler (PressableProps)", "<Pressable onPress={() => {}}>$0</Pressable>"),
        comp("TouchableOpacity", "react-native", "Opacity touch button", "<TouchableOpacity activeOpacity={0.7} onPress={() => {}}>$0</TouchableOpacity>"),
        comp("ScrollView", "react-native", "Scrollable container", "<ScrollView contentContainerStyle={{}}>$0</ScrollView>"),
        comp("FlatList", "react-native", "Virtualized list", "<FlatList\n  data={[]}\n  keyExtractor={(item, i) => String(i)}\n  renderItem={({ item }) => <View />}\n/>"),
        comp("Image", "react-native", "Image view (ImageProps)", "<Image source={require('$0')} />"),
        comp("TextInput", "react-native", "Text input field", "<TextInput placeholder=\"$0\" value={} onChangeText={} />"),
        comp("SafeAreaView", "react-native-safe-area-context", "Safe area wrapper", "<SafeAreaView style={{ flex: 1 }}>$0</SafeAreaView>"),
        comp("ActivityIndicator", "react-native", "Loading spinner", "<ActivityIndicator size=\"small\" color=\"#3574F0\" />"),
        comp("Modal", "react-native", "Modal dialog overlay", "<Modal visible={true} transparent animationType=\"fade\">$0</Modal>"),
        comp("StatusBar", "expo-status-bar", "System status bar control", "<StatusBar style=\"light\" />"),
        comp("Link", "expo-router", "Expo Router navigation link", "<Link href=\"/$0\"></Link>"),
        comp("Stack", "expo-router", "Expo Router stack navigator", "<Stack screenOptions={{ headerShown: false }} />"),
        comp("Tabs", "expo-router", "Expo Router tab navigator", "<Tabs screenOptions={{ headerShown: false }}>$0</Tabs>")
    );

    private static final List<CompletionItem> HOOKS = List.of(
        hook("useState", "react", "<T>(initial: T) => [T, Dispatch<T>]", "useState($0)"),
        hook("useEffect", "react", "(effect: EffectCallback, deps?) => void", "useEffect(() => {\n  $0\n}, [])"),
        hook("useMemo", "react", "<T>(factory: () => T, deps) => T", "useMemo(() => $0, [])"),
        hook("useCallback", "react", "<T>(fn: T, deps) => T", "useCallback(($0) => {}, [])"),
        hook("useRef", "react", "<T>(initial: T) => MutableRefObject<T>", "useRef($0)"),
        hook("useContext", "react", "<T>(ctx: Context<T>) => T", "useContext($0)"),
        hook("useColorScheme", "react-native", "() => 'light' | 'dark' | null", "useColorScheme()"),
        hook("useWindowDimensions", "react-native", "() => ScaledSize", "useWindowDimensions()"),
        hook("useRouter", "expo-router", "() => Router", "useRouter()"),
        hook("useLocalSearchParams", "expo-router", "<T>() => T", "useLocalSearchParams()"),
        hook("useSegments", "expo-router", "() => string[]", "useSegments()"),
        hook("usePathname", "expo-router", "() => string", "usePathname()")
    );

    private static final List<CompletionItem> JSX_PROPS = List.of(
        prop("style", "StyleProp<ViewStyle | TextStyle>", "style={{ $0 }}"),
        prop("className", "NativeWind utility classes", "className=\"$0\""),
        prop("onPress", "(event: GestureResponderEvent) => void", "onPress={() => {$0}}"),
        prop("onLongPress", "(event: GestureResponderEvent) => void", "onLongPress={() => {$0}}"),
        prop("data", "ReadonlyArray<ItemT>", "data={$0}"),
        prop("renderItem", "ListRenderItem<ItemT>", "renderItem={({ item }) => ($0)}"),
        prop("keyExtractor", "(item: ItemT, index: number) => string", "keyExtractor={(item, index) => String(index)}"),
        prop("contentContainerStyle", "StyleProp<ViewStyle>", "contentContainerStyle={{ $0 }}"),
        prop("horizontal", "boolean", "horizontal"),
        prop("showsVerticalScrollIndicator", "boolean", "showsVerticalScrollIndicator={false}"),
        prop("placeholder", "string", "placeholder=\"$0\""),
        prop("value", "string", "value={$0}"),
        prop("onChangeText", "(text: string) => void", "onChangeText={$0}"),
        prop("source", "ImageSourcePropType", "source={$0}"),
        prop("activeOpacity", "number (0..1)", "activeOpacity={0.7}"),
        prop("testID", "string", "testID=\"$0\""),
        prop("accessible", "boolean", "accessible")
    );

    private static final List<CompletionItem> STYLE_PROPS = List.of(
        style("flex", "number", "flex: 1"),
        style("flexDirection", "'row' | 'column' | 'row-reverse'", "flexDirection: 'row'"),
        style("justifyContent", "'center' | 'space-between' | 'flex-start' | 'flex-end'", "justifyContent: 'center'"),
        style("alignItems", "'center' | 'stretch' | 'flex-start' | 'flex-end'", "alignItems: 'center'"),
        style("gap", "number", "gap: $0"),
        style("padding", "number", "padding: $0"),
        style("paddingHorizontal", "number", "paddingHorizontal: $0"),
        style("paddingVertical", "number", "paddingVertical: $0"),
        style("margin", "number", "margin: $0"),
        style("marginTop", "number", "marginTop: $0"),
        style("backgroundColor", "ColorValue", "backgroundColor: '$0'"),
        style("borderRadius", "number", "borderRadius: $0"),
        style("borderWidth", "number", "borderWidth: 1"),
        style("borderColor", "ColorValue", "borderColor: '$0'"),
        style("elevation", "number (Android shadow)", "elevation: $0"),
        style("shadowColor", "ColorValue (iOS shadow)", "shadowColor: '#000'"),
        style("position", "'relative' | 'absolute'", "position: 'absolute'"),
        style("width", "DimensionValue", "width: $0"),
        style("height", "DimensionValue", "height: $0"),
        style("fontSize", "number", "fontSize: $0"),
        style("fontWeight", "'400' | '500' | '600' | '700'", "fontWeight: '600'"),
        style("color", "ColorValue", "color: '$0'")
    );

    private static final Map<String, List<CompletionItem>> DOT_APIS = Map.of(
        "StyleSheet", List.of(
            dot("create", "StyleSheet", "<T extends NamedStyles<T>>(styles: T) => T", "create({\n  container: {\n    flex: 1,\n  },\n})"),
            dot("flatten", "StyleSheet", "(style) => flattenedStyle", "flatten($0)"),
            dot("absoluteFillObject", "StyleSheet", "{ position: 'absolute', left: 0, right: 0, top: 0, bottom: 0 }", "absoluteFillObject"),
            dot("hairlineWidth", "StyleSheet", "number", "hairlineWidth")
        ),
        "Platform", List.of(
            dot("OS", "Platform", "'ios' | 'android' | 'windows' | 'macos' | 'web'", "OS === 'android'"),
            dot("select", "Platform", "<T>(specifics: PlatformSelect<T>) => T", "select({ ios: $0, android: , default:  })"),
            dot("Version", "Platform", "number | string", "Version")
        ),
        "Dimensions", List.of(
            dot("get", "Dimensions", "('window' | 'screen') => ScaledSize", "get('window')")
        ),
        "Alert", List.of(
            dot("alert", "Alert", "(title, message?, buttons?) => void", "alert('$0', '')")
        ),
        "SplashScreen", List.of(
            dot("preventAutoHideAsync", "expo-splash-screen", "() => Promise<boolean>", "preventAutoHideAsync()"),
            dot("hideAsync", "expo-splash-screen", "() => Promise<boolean>", "hideAsync()")
        ),
        "router", List.of(
            dot("push", "expo-router", "(href: Href) => void", "push('/$0')"),
            dot("replace", "expo-router", "(href: Href) => void", "replace('/$0')"),
            dot("back", "expo-router", "() => void", "back()")
        )
    );

    private final Map<String, String> workspaceExports = new LinkedHashMap<>();
    private Path workspaceRoot;
    private boolean hasNativeWind;

    public void setWorkspace(Path root) {
        this.workspaceRoot = root;
        this.workspaceExports.clear();
        this.hasNativeWind = false;
        if (root == null || !Files.isDirectory(root)) return;

        Path pkg = root.resolve("package.json");
        if (Files.isRegularFile(pkg)) {
            try {
                hasNativeWind = Files.readString(pkg).contains("nativewind");
            } catch (Exception ignored) { }
        }

        CompletableFuture.runAsync(() -> indexWorkspaceSymbols(root));
    }

    private void indexWorkspaceSymbols(Path root) {
        Map<String, String> discovered = new LinkedHashMap<>();
        Path src = Files.isDirectory(root.resolve("src")) ? root.resolve("src") : root;
        try (var stream = Files.walk(src, 6)) {
            stream.filter(Files::isRegularFile).forEach(p -> {
                String rel = root.relativize(p).toString().replace('\\', '/');
                if (rel.contains("node_modules") || !(rel.endsWith(".tsx") || rel.endsWith(".ts") || rel.endsWith(".jsx") || rel.endsWith(".js"))) {
                    return;
                }
                try {
                    String text = Files.readString(p);
                    Matcher m = EXPORT_SYMBOL.matcher(text);
                    while (m.find()) {
                        String sym = m.group(1);
                        String mod = toImportSpecifier(rel);
                        discovered.putIfAbsent(sym, mod);
                    }
                } catch (Exception ignored) { }
            });
        } catch (Exception ignored) { }
        synchronized (workspaceExports) {
            workspaceExports.clear();
            workspaceExports.putAll(discovered);
        }
    }

    private static String toImportSpecifier(String relPath) {
        String noExt = relPath.replaceAll("\\.(tsx|ts|jsx|js)$", "");
        if (noExt.startsWith("src/")) return "@/" + noExt.substring(4);
        return "./" + noExt;
    }

    public List<CompletionItem> snippets(String fileName) {
        String baseName = sanitizeComponentName(fileName);
        boolean nw = hasNativeWind;
        String rnfeBody = nw
            ? "import { View, Text } from 'react-native';\n\nexport default function " + baseName + "() {\n  return (\n    <View className=\"flex-1 items-center justify-center\">\n      <Text className=\"text-base text-white\">" + baseName + "</Text>\n    </View>\n  );\n}\n"
            : "import { StyleSheet, Text, View } from 'react-native';\n\nexport default function " + baseName + "() {\n  return (\n    <View style={styles.container}>\n      <Text>" + baseName + "</Text>\n    </View>\n  );\n}\n\nconst styles = StyleSheet.create({\n  container: {\n    flex: 1,\n    alignItems: 'center',\n    justifyContent: 'center',\n  },\n});\n";

        return List.of(
            snip("rnfe", "React Native Component (Export)", rnfeBody),
            snip("rnfs", "React Native Typed Component", "import React from 'react';\nimport { StyleSheet, View } from 'react-native';\n\nexport function " + baseName + "() {\n  return <View style={styles.container} />;\n}\n\nconst styles = StyleSheet.create({\n  container: {\n    flex: 1,\n  },\n});\n"),
            snip("rns", "StyleSheet.create boilerplate", "const styles = StyleSheet.create({\n  container: {\n    flex: 1,\n  },\n});"),
            snip("useS", "useState<T>(initial) hook", "const [state, setState] = useState($0);"),
            snip("useE", "useEffect(() => {}, []) hook", "useEffect(() => {\n  $0\n}, []);"),
            snip("flist", "<FlatList /> typed boilerplate", "<FlatList\n  data={[]}\n  keyExtractor={(item, index) => String(index)}\n  renderItem={({ item }) => (\n    <View />\n  )}\n/>"),
            snip("exscreen", "Expo Router Screen + Stack.Screen", "import { Stack } from 'expo-router';\nimport { View, Text } from 'react-native';\n\nexport default function " + baseName + "() {\n  return (\n    <View style={{ flex: 1 }}>\n      <Stack.Screen options={{ title: '" + baseName + "' }} />\n      <Text>" + baseName + "</Text>\n    </View>\n  );\n}\n")
        );
    }

    public CompletionQuery queryAt(String text, int caretPos, String fileName) {
        if (text == null || caretPos < 0 || caretPos > text.length()) {
            return new CompletionQuery("", caretPos, List.of());
        }

        // Check dot member completion (e.g., StyleSheet. or Platform.)
        int scan = caretPos - 1;
        while (scan >= 0 && isIdentChar(text.charAt(scan))) scan--;
        String prefix = text.substring(scan + 1, caretPos);
        int replaceStart = scan + 1;
        if (!prefix.isEmpty() && Character.isDigit(prefix.charAt(0))) {
            return new CompletionQuery("", caretPos, List.of());
        }

        if (scan >= 0 && text.charAt(scan) == '.') {
            int objEnd = scan;
            int objStart = objEnd - 1;
            while (objStart >= 0 && isIdentChar(text.charAt(objStart))) objStart--;
            String target = text.substring(objStart + 1, objEnd);
            List<CompletionItem> dotItems = DOT_APIS.getOrDefault(target, List.of());
            if (!dotItems.isEmpty()) {
                return new CompletionQuery(prefix, replaceStart, filterByPrefix(dotItems, prefix));
            }
        }

        // Check JSX tag opening (<Vi or <View)
        if (scan >= 0 && text.charAt(scan) == '<') {
            List<CompletionItem> allComps = new ArrayList<>(RN_COMPONENTS);
            synchronized (workspaceExports) {
                workspaceExports.forEach((sym, mod) -> {
                    if (!sym.isEmpty() && Character.isUpperCase(sym.charAt(0))) {
                        allComps.add(comp(sym, mod, "Project Component", "<" + sym + ">$0</" + sym + ">"));
                    }
                });
            }
            return new CompletionQuery(prefix, replaceStart, filterByPrefix(allComps, prefix));
        }

        // Check inside opening JSX tag attributes (<View ... )
        if (isInsideJsxTagAttributes(text, scan)) {
            return new CompletionQuery(prefix, replaceStart, filterByPrefix(JSX_PROPS, prefix));
        }

        // Check inside style={{ ... }} or StyleSheet.create({ ... })
        if (isInsideStyleContext(text, caretPos)) {
            return new CompletionQuery(prefix, replaceStart, filterByPrefix(STYLE_PROPS, prefix));
        }

        // Default identifier / hook / snippet suggestions
        List<CompletionItem> pool = new ArrayList<>(snippets(fileName));
        pool.addAll(HOOKS);
        pool.addAll(RN_COMPONENTS);
        synchronized (workspaceExports) {
            workspaceExports.forEach((sym, mod) ->
                pool.add(new CompletionItem(sym, sym, "Workspace symbol", mod,
                    !sym.isEmpty() && Character.isUpperCase(sym.charAt(0)) ? Kind.COMPONENT : Kind.HOOK,
                    sym, mod, 0))
            );
        }
        return new CompletionQuery(prefix, replaceStart, filterByPrefix(pool, prefix));
    }

    /** Tries expanding a Live Template matching the word immediately before the caret (`rnfe` + Tab, etc.). */
    public CompletionItem findLiveTemplate(String text, int caretPos, String fileName) {
        if (text == null || caretPos <= 0 || caretPos > text.length()) return null;
        int start = caretPos - 1;
        while (start >= 0 && isIdentChar(text.charAt(start))) start--;
        String word = text.substring(start + 1, caretPos);
        for (CompletionItem s : snippets(fileName)) {
            if (s.label.equals(word)) return s;
        }
        return null;
    }

    /** Inserts `import { symbol } from 'module';` cleanly if missing in the document. */
    public static void ensureImport(Document doc, String symbol, String module) {
        if (symbol == null || symbol.isBlank() || module == null || module.isBlank()) return;
        try {
            String full = doc.getText(0, doc.getLength());
            Pattern already = Pattern.compile("\\b" + Pattern.quote(symbol) + "\\b");
            Matcher modImport = Pattern.compile("import\\s+\\{([^}]*)\\}\\s+from\\s+['\"]" + Pattern.quote(module) + "['\"]").matcher(full);
            if (modImport.find()) {
                String existing = modImport.group(1);
                if (already.matcher(existing).find()) return;
                String trimmed = existing.trim();
                String replacement = trimmed.isEmpty() ? " " + symbol + " " : " " + trimmed + ", " + symbol + " ";
                int start = modImport.start(1);
                int len = modImport.end(1) - start;
                doc.remove(start, len);
                doc.insertString(start, replacement, null);
                return;
            }

            // Insert after the last existing import line
            String[] lines = full.split("\n", -1);
            int insertLine = 0;
            for (int i = 0; i < lines.length; i++) {
                if (IMPORT_LINE.matcher(lines[i]).matches()) insertLine = i + 1;
                else if (i > 2 && !lines[i].isBlank()) break;
            }
            int insertOffset = 0;
            for (int i = 0; i < insertLine; i++) insertOffset += lines[i].length() + 1;
            insertOffset = Math.min(doc.getLength(), insertOffset);
            doc.insertString(insertOffset, "import { " + symbol + " } from '" + module + "';\n", null);
        } catch (Exception ignored) { }
    }

    /** Resolves Go-to-Definition for import specifiers or workspace components. */
    public DefinitionTarget resolveDefinition(String text, int offset, String currentRelPath) {
        if (workspaceRoot == null || text == null || offset < 0 || offset >= text.length()) return null;
        int lineStart = text.lastIndexOf('\n', Math.max(0, offset - 1)) + 1;
        int lineEnd = text.indexOf('\n', offset);
        if (lineEnd < 0) lineEnd = text.length();
        String line = text.substring(lineStart, lineEnd);

        // 1. Click inside an import path string ('@/components/app-tabs' or './explore')
        Matcher pathMatcher = Pattern.compile("['\"]([^'\"]+)['\"]").matcher(line);
        while (pathMatcher.find()) {
            int absStart = lineStart + pathMatcher.start(1);
            int absEnd = lineStart + pathMatcher.end(1);
            if (offset >= absStart && offset <= absEnd) {
                Path target = resolveImportPath(pathMatcher.group(1), currentRelPath);
                if (target != null && Files.isRegularFile(target)) {
                    return new DefinitionTarget(workspaceRoot.relativize(target).toString().replace('\\', '/'), 1);
                }
            }
        }

        // 2. Click on an exported workspace identifier
        int s = offset;
        while (s > 0 && isIdentChar(text.charAt(s - 1))) s--;
        int e = offset;
        while (e < text.length() && isIdentChar(text.charAt(e))) e++;
        String word = text.substring(s, e);
        if (!word.isEmpty()) {
            String mod;
            synchronized (workspaceExports) {
                mod = workspaceExports.get(word);
            }
            if (mod != null) {
                Path target = resolveImportPath(mod, currentRelPath);
                if (target != null && Files.isRegularFile(target)) {
                    int targetLine = findExportLine(target, word);
                    return new DefinitionTarget(workspaceRoot.relativize(target).toString().replace('\\', '/'), targetLine);
                }
            }
        }
        return null;
    }

    private Path resolveImportPath(String spec, String currentRelPath) {
        if (workspaceRoot == null || spec == null || spec.isBlank()) return null;
        Path base;
        if (spec.startsWith("@/")) {
            base = Files.isDirectory(workspaceRoot.resolve("src"))
                ? workspaceRoot.resolve("src").resolve(spec.substring(2))
                : workspaceRoot.resolve(spec.substring(2));
        } else if (spec.startsWith(".")) {
            Path cur = currentRelPath != null ? workspaceRoot.resolve(currentRelPath).getParent() : workspaceRoot;
            base = (cur != null ? cur : workspaceRoot).resolve(spec).normalize();
        } else {
            return null;
        }
        for (String ext : List.of("", ".tsx", ".ts", ".jsx", ".js", "/index.tsx", "/index.ts", "/index.js")) {
            Path candidate = Path.of(base.toString() + ext).normalize();
            if (Files.isRegularFile(candidate)) return candidate;
        }
        return null;
    }

    private static int findExportLine(Path file, String sym) {
        try {
            List<String> lines = Files.readAllLines(file);
            Pattern p = Pattern.compile("\\b" + Pattern.quote(sym) + "\\b");
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).contains("export") && p.matcher(lines.get(i)).find()) return i + 1;
            }
        } catch (Exception ignored) { }
        return 1;
    }

    public String hoverDoc(String text, int offset, String currentRelPath) {
        if (text == null || offset < 0 || offset >= text.length()) return null;
        int s = offset;
        while (s > 0 && isIdentChar(text.charAt(s - 1))) s--;
        int e = offset;
        while (e < text.length() && isIdentChar(text.charAt(e))) e++;
        String word = text.substring(s, e);
        for (CompletionItem c : RN_COMPONENTS) if (c.label.equals(word)) return c.label + " (" + c.sourceModule + ") — " + c.detail;
        for (CompletionItem h : HOOKS) if (h.label.equals(word)) return h.label + " (" + h.sourceModule + ") — " + h.detail;
        DefinitionTarget def = resolveDefinition(text, offset, currentRelPath);
        if (def != null) return "Ctrl+Click to open " + def.relPath() + ":" + def.line();
        return null;
    }

    /** Instant structural diagnostics + optional TypeScript compiler diagnostics. */
    public List<Diagnostic> analyzeQuickDiagnostics(String text) {
        if (text == null || text.isEmpty()) return List.of();
        List<Diagnostic> diags = new ArrayList<>();

        // Check unimported React Native core tags used in JSX
        for (CompletionItem comp : RN_COMPONENTS) {
            if (!"react-native".equals(comp.sourceModule)) continue;
            Pattern used = Pattern.compile("<" + comp.label + "(?:\\s|>|/)");
            Matcher m = used.matcher(text);
            if (m.find() && !text.contains(comp.label) == false) {
                boolean declared = Pattern.compile("\\bimport\\b[^;]*\\b" + comp.label + "\\b|\\bfunction\\s+" + comp.label + "\\b|\\bconst\\s+" + comp.label + "\\b").matcher(text).find();
                if (!declared) {
                    int line = lineNumberOf(text, m.start());
                    diags.add(new Diagnostic(
                        line, m.start() + 1, m.start() + 1 + comp.label.length(), true,
                        "Cannot find component '" + comp.label + "'.",
                        "Import '" + comp.label + "' from 'react-native'",
                        comp.label, "react-native"
                    ));
                }
            }
        }
        return diags;
    }

    /** Parses Expo Router route files from `src/app` or `app` locally. */
    public List<RouteEntry> scanExpoRoutes() {
        if (workspaceRoot == null || !Files.isDirectory(workspaceRoot)) return List.of();
        Path appDir = Files.isDirectory(workspaceRoot.resolve("src/app"))
            ? workspaceRoot.resolve("src/app")
            : workspaceRoot.resolve("app");
        if (!Files.isDirectory(appDir)) return List.of();

        List<RouteEntry> routes = new ArrayList<>();
        try (var stream = Files.walk(appDir, 4)) {
            stream.filter(Files::isRegularFile).sorted().forEach(p -> {
                String rel = workspaceRoot.relativize(p).toString().replace('\\', '/');
                String name = p.getFileName().toString();
                if (!(name.endsWith(".tsx") || name.endsWith(".ts") || name.endsWith(".jsx") || name.endsWith(".js"))) return;
                String sub = appDir.relativize(p).toString().replace('\\', '/').replaceAll("\\.(tsx|ts|jsx|js)$", "");
                String urlPath = "/" + sub.replaceAll("(^|/)index$", "");
                if (urlPath.isEmpty()) urlPath = "/";
                String kind = name.startsWith("_layout") ? "LAYOUT" : (name.contains("[") ? "DYNAMIC" : "SCREEN");
                routes.add(new RouteEntry(name, urlPath, rel, kind));
            });
        } catch (Exception ignored) { }
        return routes;
    }

    public record RouteEntry(String fileName, String routePath, String relPath, String kind) { }

    /** Extracts JSX tree structure from a TSX file for the RN Layout Inspector. */
    public static List<InspectedNode> extractJsxTree(String text) {
        List<InspectedNode> list = new ArrayList<>();
        if (text == null) return list;
        Pattern tag = Pattern.compile("<(/?)([A-Z][A-Za-z0-9_.]*)([^>]*?)(/?)>");
        Matcher m = tag.matcher(text);
        int depth = 0;
        while (m.find() && list.size() < 40) {
            boolean closing = "/".equals(m.group(1));
            boolean selfClosing = "/".equals(m.group(4));
            String name = m.group(2);
            String attrs = m.group(3) == null ? "" : m.group(3).trim();
            if (closing) {
                depth = Math.max(0, depth - 1);
            } else {
                int line = lineNumberOf(text, m.start());
                list.add(new InspectedNode(name, attrs, depth, line));
                if (!selfClosing) depth++;
            }
        }
        return list;
    }

    public record InspectedNode(String tag, String attrs, int depth, int line) { }

    /** Runs `tsc --noEmit` asynchronously if workspace has TypeScript installed. */
    public CompletableFuture<List<Diagnostic>> runTypeScriptCheck(String relPath) {
        if (workspaceRoot == null || relPath == null || !(relPath.endsWith(".ts") || relPath.endsWith(".tsx"))) {
            return CompletableFuture.completedFuture(List.of());
        }
        Path tscJs = workspaceRoot.resolve("node_modules/typescript/bin/tsc");
        if (!Files.isRegularFile(tscJs)) return CompletableFuture.completedFuture(List.of());

        return CompletableFuture.supplyAsync(() -> {
            List<Diagnostic> result = new ArrayList<>();
            try {
                Process p = new ProcessBuilder("node", tscJs.toString(), "--noEmit", "--pretty", "false")
                    .directory(workspaceRoot.toFile())
                    .redirectErrorStream(true)
                    .start();
                String normRel = relPath.replace('\\', '/');
                try (var reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    Pattern pat = Pattern.compile("^(.+?)\\((\\d+),(\\d+)\\):\\s+(error|warning)\\s+TS\\d+:\\s+(.+)$");
                    while ((line = reader.readLine()) != null) {
                        Matcher m = pat.matcher(line.trim());
                        if (m.find()) {
                            String file = m.group(1).replace('\\', '/');
                            if (file.endsWith(normRel)) {
                                int ln = Integer.parseInt(m.group(2));
                                boolean err = "error".equals(m.group(4));
                                result.add(new Diagnostic(ln, -1, -1, err, m.group(5), null, null, null));
                            }
                        }
                    }
                }
                p.waitFor();
            } catch (Exception ignored) { }
            return result;
        });
    }

    private static List<CompletionItem> filterByPrefix(List<CompletionItem> items, String prefix) {
        if (prefix == null || prefix.isEmpty()) return items.subList(0, Math.min(24, items.size()));
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<CompletionItem> ranked = new ArrayList<>();
        for (CompletionItem item : items) {
            String l = item.label.toLowerCase(Locale.ROOT);
            if (l.startsWith(lower)) ranked.add(item);
        }
        ranked.sort(Comparator.comparing(CompletionItem::label));
        return ranked.subList(0, Math.min(24, ranked.size()));
    }

    private static boolean isInsideJsxTagAttributes(String text, int beforePrefix) {
        int lt = text.lastIndexOf('<', beforePrefix);
        int gt = text.lastIndexOf('>', beforePrefix);
        if (lt <= gt || lt < 0) return false;
        String between = text.substring(lt, beforePrefix + 1);
        return between.matches("<[A-Z][A-Za-z0-9_]*\\s+.*");
    }

    private static boolean isInsideStyleContext(String text, int caretPos) {
        int lookback = Math.max(0, caretPos - 260);
        String snippet = text.substring(lookback, caretPos);
        int lastBrace = snippet.lastIndexOf('{');
        if (lastBrace < 0) return false;
        String before = snippet.substring(0, lastBrace);
        return before.contains("style=") || before.contains("StyleSheet.create") || before.contains("contentContainerStyle=");
    }

    private static int lineNumberOf(String text, int offset) {
        int line = 1;
        for (int i = 0; i < Math.min(offset, text.length()); i++) if (text.charAt(i) == '\n') line++;
        return line;
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static String sanitizeComponentName(String fileName) {
        if (fileName == null || fileName.isBlank()) return "Screen";
        String base = Path.of(fileName).getFileName().toString().replaceAll("\\.(tsx|ts|jsx|js)$", "");
        String cleaned = base.replaceAll("[^A-Za-z0-9]", "");
        if (cleaned.isEmpty()) return "Screen";
        return Character.toUpperCase(cleaned.charAt(0)) + cleaned.substring(1);
    }

    private static CompletionItem comp(String name, String mod, String detail, String insert) {
        return new CompletionItem(name, insert, detail, mod, Kind.COMPONENT, name, mod, 0);
    }

    private static CompletionItem hook(String name, String mod, String detail, String insert) {
        return new CompletionItem(name, insert, detail, mod, Kind.HOOK, name, mod, 0);
    }

    private static CompletionItem prop(String name, String detail, String insert) {
        return new CompletionItem(name, insert, detail, "JSX Prop", Kind.PROP, null, null, 0);
    }

    private static CompletionItem style(String name, String detail, String insert) {
        return new CompletionItem(name, insert, detail, "RN Style", Kind.STYLE, null, null, 0);
    }

    private static CompletionItem dot(String name, String owner, String detail, String insert) {
        return new CompletionItem(name, insert, detail, owner, Kind.HOOK, null, null, 0);
    }

    private static CompletionItem snip(String abbr, String detail, String body) {
        return new CompletionItem(abbr, body, detail, "Live Template", Kind.SNIPPET, null, null, 0);
    }
}
