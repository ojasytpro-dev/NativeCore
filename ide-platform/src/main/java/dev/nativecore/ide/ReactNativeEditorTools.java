package dev.nativecore.ide;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorCustomElementRenderer;
import com.intellij.openapi.editor.EditorKind;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.event.EditorFactoryEvent;
import com.intellij.openapi.editor.event.EditorFactoryListener;
import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.util.Key;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;

import javax.swing.Timer;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

public final class ReactNativeEditorTools implements EditorFactoryListener {
    private static final Key<Swatches> SWATCHES = Key.create("nativecore.color.swatches");
    private static final Pattern COLORS = Pattern.compile(
        "(?i)(?<![\\w#])#([0-9a-f]{8}|[0-9a-f]{6}|[0-9a-f]{4}|[0-9a-f]{3})(?![\\w])" +
        "|\\brgba?\\(\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})\\s*,\\s*(\\d{1,3})(?:\\s*,\\s*((?:\\d+)?(?:\\.\\d+)?))?\\s*\\)");

    @Override public void editorCreated(@NotNull EditorFactoryEvent event) {
        var editor = event.getEditor();
        com.intellij.openapi.application.ApplicationManager.getApplication().invokeLater(() -> attach(editor));
    }

    private static void attach(Editor editor) {
        var project = editor.getProject();
        if (editor.isDisposed() || editor.getEditorKind() != EditorKind.MAIN_EDITOR ||
                project == null || project.isDisposed() || !ReactNativeWorkspace.of(project).isMobile()) return;
        var file = FileDocumentManager.getInstance().getFile(editor.getDocument());
        if (file == null || !file.getName().matches("(?i).+\\.(tsx?|jsx?)") ||
                !com.intellij.openapi.roots.ProjectFileIndex.getInstance(project).isInContent(file)) return;
        ScriptIntelligence.attach(editor, file);
        var swatches = new Swatches(editor, file);
        editor.putUserData(SWATCHES, swatches);
        editor.getDocument().addDocumentListener(swatches);
        swatches.refresh();
        String root = project.getBasePath();
        String path = file.getPath();
        if (root != null && path.startsWith(root + "/") &&
                path.substring(root.length() + 1).matches("(?:src/)?(?:App|index)\\.(?:tsx?|jsx?)")) {
            var highlighter = editor.getMarkupModel().addLineHighlighter(0, HighlighterLayer.ADDITIONAL_SYNTAX, null);
            var manager = ActionManager.getInstance();
            var run = manager.getAction("NativeCore.RunAndroid");
            highlighter.setGutterIconRenderer(new GutterIconRenderer() {
                @Override public javax.swing.Icon getIcon() { return com.intellij.icons.AllIcons.Actions.Execute; }
                @Override public String getTooltipText() { return "Run on Android · right-click for React Native actions"; }
                @Override public boolean isNavigateAction() { return true; }
                @Override public com.intellij.openapi.actionSystem.AnAction getClickAction() { return run; }
                @Override public DefaultActionGroup getPopupMenuActions() {
                    var group = new DefaultActionGroup();
                    for (String id : List.of("NativeCore.RunAndroid", "NativeCore.OpenDevTools", "NativeCore.DevMenu",
                            "NativeCore.Reload", "NativeCore.Inspector")) {
                        var action = manager.getAction(id);
                        if (action != null) group.add(action);
                    }
                    return group;
                }
                @Override public boolean equals(Object other) { return this == other; }
                @Override public int hashCode() { return System.identityHashCode(this); }
            });
        }
    }

    @Override public void editorReleased(@NotNull EditorFactoryEvent event) {
        var editor = event.getEditor();
        var swatches = editor.getUserData(SWATCHES);
        if (swatches != null) {
            ScriptIntelligence.detach(editor);
            swatches.timer.stop();
            if (swatches.assets != null) swatches.assets.clear();
            editor.getDocument().removeDocumentListener(swatches);
            editor.putUserData(SWATCHES, null);
        }
    }

    private static final class Swatches implements DocumentListener {
        private final Editor editor;
        private final List<Inlay<?>> inlays = new ArrayList<>();
        private final Timer timer = new Timer(180, event -> refresh());

        private final AssetPreviews assets;

        Swatches(Editor editor, com.intellij.openapi.vfs.VirtualFile file) {
            this.editor = editor;
            String root = editor.getProject().getBasePath();
            assets = root != null && file.isInLocalFileSystem() && file.getName().matches("(?i).+\\.[tj]sx")
                ? new AssetPreviews(editor, file.toNioPath(), java.nio.file.Path.of(root)) : null;
            timer.setRepeats(false);
        }
        @Override public void documentChanged(@NotNull DocumentEvent event) { timer.restart(); }

        void refresh() {
            if (editor.isDisposed()) return;
            if (assets != null) assets.refresh();
            inlays.forEach(Inlay::dispose);
            inlays.clear();
            var document = editor.getDocument();
            if (document.getTextLength() > 250_000) return;
            var matcher = COLORS.matcher(document.getImmutableCharSequence());
            editor.getInlayModel().execute(true, () -> {
                while (matcher.find() && inlays.size() < 250) {
                    Color color = parse(matcher);
                    if (color != null) {
                        var inlay = editor.getInlayModel().addInlineElement(matcher.start(), true, new ColorChip(color));
                        if (inlay != null) inlays.add(inlay);
                    }
                }
            });
        }
    }

    private static Color parse(java.util.regex.Matcher matcher) {
        String hex = matcher.group(1);
        if (hex != null) {
            if (hex.length() <= 4) {
                var expanded = new StringBuilder();
                for (char c : hex.toCharArray()) expanded.append(c).append(c);
                hex = expanded.toString();
            }
            if (hex.length() == 6) hex += "ff";
            long rgba = Long.parseLong(hex, 16);
            return new Color((int) (rgba >>> 24), (int) (rgba >>> 16) & 255, (int) (rgba >>> 8) & 255, (int) rgba & 255);
        }
        try {
            String alpha = matcher.group(5);
            return new Color(Integer.parseInt(matcher.group(2)), Integer.parseInt(matcher.group(3)),
                Integer.parseInt(matcher.group(4)), alpha == null ? 255 : (int) Math.round(255 * Double.parseDouble(alpha)));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    @SuppressWarnings("rawtypes")
    private record ColorChip(Color color) implements EditorCustomElementRenderer {
        @Override public int calcWidthInPixels(@NotNull Inlay inlay) { return JBUI.scale(15); }
        @Override public void paint(@NotNull Inlay inlay, @NotNull Graphics graphics,
                                    @NotNull Rectangle bounds, @NotNull TextAttributes attributes) {
            int size = JBUI.scale(9);
            int x = bounds.x + JBUI.scale(2), y = bounds.y + (bounds.height - size) / 2;
            graphics.setColor(new JBColor(0xE3E4E6, 0x34363B));
            graphics.fillRect(x, y, size, size);
            graphics.setColor(color);
            graphics.fillRect(x, y, size, size);
            graphics.setColor(JBColor.border());
            graphics.drawRect(x, y, size, size);
        }
    }
}
