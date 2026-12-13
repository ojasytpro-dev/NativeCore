package dev.nativecore.ide;

import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import nativecore.Json;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.Set;
import java.util.TreeSet;

public final class ConvertSvgAction extends DumbAwareAction {
    private static final Set<String> TAGS = Set.of("Svg", "G", "Path", "Rect", "Circle", "Ellipse",
        "Line", "Polygon", "Polyline", "Defs", "ClipPath", "Mask", "LinearGradient", "RadialGradient",
        "Stop", "Pattern", "Symbol", "Use", "Text", "TSpan", "TextPath", "Marker");

    private static boolean accepts(VirtualFile file) {
        return file != null && !file.isDirectory() && "svg".equalsIgnoreCase(file.getExtension());
    }

    @Override public @NotNull ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }
    @Override public void update(@NotNull AnActionEvent event) {
        event.getPresentation().setEnabledAndVisible(event.getProject() != null && accepts(event.getData(CommonDataKeys.VIRTUAL_FILE)));
    }

    @Override public void actionPerformed(@NotNull AnActionEvent event) {
        var project = event.getProject();
        var file = event.getData(CommonDataKeys.VIRTUAL_FILE);
        if (project == null || !accepts(file)) return;
        try {
            if (file.getLength() > 1_048_576) throw new IOException("Choose an SVG under 1 MiB.");
            var document = FileDocumentManager.getInstance().getDocument(file);
            String source = document == null ? VfsUtil.loadText(file) : document.getText();
            String name = componentName(file.getNameWithoutExtension());
            String result = convert(name, source);
            var parent = file.getParent();
            String filename = name + ".tsx";
            if (parent.findChild(filename) != null) throw new IOException(filename + " already exists.");
            VirtualFile output = WriteCommandAction.writeCommandAction(project).withName("Convert SVG to TSX").compute(() -> {
                var created = parent.createChildData(this, filename);
                VfsUtil.saveText(created, result);
                return created;
            });
            FileEditorManager.getInstance(project).openFile(output, true);
        } catch (IOException | IllegalArgumentException ex) {
            Messages.showErrorDialog(project, ex.getMessage(), "Cannot Convert SVG");
        }
    }

    static String componentName(String base) {
        var name = new StringBuilder();
        for (String word : base.split("[^A-Za-z0-9]+")) {
            if (!word.isEmpty()) name.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        if (name.isEmpty() || Character.isDigit(name.charAt(0))) name.insert(0, "Asset");
        return name.append("Icon").toString();
    }

    static Element parse(String source) throws IOException {
        if (source.length() > 1_048_576 || source.contains("<!DOCTYPE")) throw new IOException("Unsupported SVG size or DOCTYPE.");
        try {
            Element root = JDOMUtil.load(source);
            if (!root.getName().equals("svg")) throw new IOException("Expected an SVG root.");
            return root;
        } catch (org.jdom.JDOMException ex) {
            throw new IOException("Invalid SVG XML.", ex);
        }
    }

    static String convert(String name, String source) throws IOException {
        var imports = new TreeSet<String>();
        var body = new StringBuilder();
        emit(parse(source), 0, imports, body);
        String components = imports.isEmpty() ? "" : String.join(", ", imports) + ", ";
        return "import React from 'react';\nimport Svg, { " + components + "type SvgProps } from 'react-native-svg';\n\n"
            + "export default function " + name + "(props: SvgProps) {\n  return (\n" + body + "  );\n}\n";
    }

    private static void emit(Element element, int depth, Set<String> imports, StringBuilder out) throws IOException {
        String raw = element.getName();
        if (Set.of("title", "desc", "metadata").contains(raw)) return;
        String tag = raw.equals("tspan") ? "TSpan" : Character.toUpperCase(raw.charAt(0)) + raw.substring(1);
        if (depth > 64 || !TAGS.contains(tag)) throw new IOException("Unsupported SVG element or nesting: " + raw);
        if (!tag.equals("Svg")) imports.add(tag);
        String pad = "  ".repeat(depth + 2);
        out.append(pad).append('<').append(tag);
        var attributes = new java.util.LinkedHashMap<String, String>();
        for (var attr : element.getAttributes()) {
            String key = attr.getName();
            if (key.equals("style")) {
                for (String declaration : attr.getValue().split(";")) {
                    if (declaration.isBlank()) continue;
                    var pair = declaration.split(":", 2);
                    if (pair.length != 2) throw new IOException("Invalid inline style.");
                    attributes.put(pair[0].trim(), pair[1].trim());
                }
            } else if (!key.equals("version") && !key.startsWith("data-")) {
                attributes.put(key, attr.getValue());
            }
        }
        for (var entry : attributes.entrySet()) {
            String key = entry.getKey(), value = entry.getValue();
            if (!key.matches("[a-zA-Z][a-zA-Z0-9-]*") || key.toLowerCase(java.util.Locale.ROOT).startsWith("on")
                    || key.equals("class") || (key.equals("href") && !value.startsWith("#"))) {
                throw new IOException("Unsupported SVG attribute: " + key);
            }
            var prop = new StringBuilder();
            for (String word : key.split("-")) {
                if (!word.isEmpty()) prop.append(prop.isEmpty() ? word : Character.toUpperCase(word.charAt(0)) + word.substring(1));
            }
            out.append(' ').append(prop).append("={").append(Json.stringify(value)).append('}');
        }
        if (depth == 0) out.append(" {...props}");
        if (element.getContent().isEmpty()) {
            out.append(" />\n");
            return;
        }
        out.append(">\n");
        for (var child : element.getContent()) {
            if (child instanceof Element nested) emit(nested, depth + 1, imports, out);
            if (child instanceof org.jdom.Text text && !text.getText().isBlank())
                out.append(pad).append("  {").append(Json.stringify(text.getText())).append("}\n");
        }
        out.append(pad).append("</").append(tag).append(">\n");
    }
}
