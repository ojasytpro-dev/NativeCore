package dev.nativecore.ide;

import com.intellij.codeInspection.*;
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.json.psi.*;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.vfs.*;
import com.intellij.psi.PsiFile;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/** Inspect only direct dependencies, without resolving packages or executing project JavaScript. */
public final class NativeModuleInspection extends LocalInspectionTool {
    private static final String BABEL = "babel.config.js";
    private static final String MANIFEST = "android/app/src/main/AndroidManifest.xml";
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String PLUGIN = "react-native-reanimated/plugin";
    private static final Map<String, List<String>> HARDWARE = Map.of(
        "expo-camera", List.of("CAMERA"),
        "react-native-vision-camera", List.of("CAMERA"),
        "expo-location", List.of("ACCESS_COARSE_LOCATION", "ACCESS_FINE_LOCATION"),
        "react-native-permissions", List.of("CAMERA", "ACCESS_COARSE_LOCATION", "RECORD_AUDIO")
    );

    @Override public ProblemDescriptor[] checkFile(@NotNull PsiFile file, @NotNull InspectionManager manager, boolean onTheFly) {
        if (!(file instanceof JsonFile json) || !"package.json".equals(file.getName())
                || !(json.getTopLevelValue() instanceof JsonObject pkg) || file.getVirtualFile() == null) return null;
        var root = file.getVirtualFile().getParent();
        if (root == null || !root.getPath().equals(file.getProject().getBasePath())) return null;
        var problems = new ArrayList<ProblemDescriptor>();
        Set<String> permissions = null;
        for (String section : List.of("dependencies", "devDependencies")) {
            var property = pkg.findProperty(section);
            if (property == null || !(property.getValue() instanceof JsonObject dependencies)) continue;
            for (var dep : dependencies.getPropertyList()) {
                String name = dep.getName();
                try {
                    String warning;
                    LocalQuickFix[] fixes;
                    if (name.equals("react-native-reanimated")) {
                        var config = root.findChild(BABEL);
                        if (config != null && hasPlugin(text(config))) continue;
                        warning = "Reanimated Babel plugin is missing from " + BABEL;
                        fixes = new LocalQuickFix[]{new Fix(null)};
                    } else if (HARDWARE.containsKey(name)) {
                        var manifest = root.findFileByRelativePath(MANIFEST);
                        // Managed Expo projects generate their manifest during prebuild.
                        if (manifest == null) continue;
                        if (permissions == null) permissions = permissions(text(manifest));
                        var choices = HARDWARE.get(name);
                        if (name.equals("react-native-permissions") ? permissions.stream().anyMatch(p ->
                                !Set.of("INTERNET", "ACCESS_NETWORK_STATE", "VIBRATE", "WAKE_LOCK").contains(p))
                                : choices.stream().anyMatch(permissions::contains)) continue;
                        warning = name + " has no matching Android permission. " +
                            (name.equals("react-native-permissions") ? "Choose only the hardware your app uses."
                                : "Expected " + String.join(" or ", choices) + ".");
                        fixes = choices.stream().map(Fix::new).toArray(LocalQuickFix[]::new);
                    } else continue;
                    problems.add(manager.createProblemDescriptor(dep.getNameElement(), warning, onTheFly,
                        fixes, ProblemHighlightType.GENERIC_ERROR_OR_WARNING));
                } catch (IOException ignored) {
                    // Incomplete XML and unreadable files are not evidence of a missing permission.
                }
            }
        }
        return problems.toArray(ProblemDescriptor[]::new);
    }

    private static String text(VirtualFile file) throws IOException {
        if (file.getLength() > 1_048_576) throw new IOException("Configuration exceeds 1 MiB.");
        var doc = FileDocumentManager.getInstance().getCachedDocument(file);
        return doc == null ? VfsUtil.loadText(file) : doc.getText();
    }

    static Set<String> permissions(String xml) throws IOException {
        if (xml.contains("<!DOCTYPE")) throw new IOException("Unsupported manifest DOCTYPE.");
        try {
            var root = JDOMUtil.load(xml);
            if (!root.getName().equals("manifest")) throw new IOException("Expected an Android manifest.");
            var result = new HashSet<String>();
            for (var element : root.getChildren("uses-permission")) {
                var value = element.getAttributeValue("name", org.jdom.Namespace.getNamespace("android", ANDROID));
                if (value != null && value.startsWith("android.permission.")) result.add(value.substring("android.permission.".length()));
            }
            return result;
        } catch (org.jdom.JDOMException ex) { throw new IOException("Fix the manifest XML first.", ex); }
    }

    static String addPermission(String xml, String permission) throws IOException {
        if (permissions(xml).contains(permission)) return xml;
        var tag = Pattern.compile("(?s)<!--.*?-->|<manifest\\b(?:[^>\"']|\"[^\"]*\"|'[^']*')*>").matcher(xml);
        while (tag.find()) {
            if (!tag.group().startsWith("<manifest")) continue;
            String prefix = tag.group().contains("xmlns:android") ? "" : " xmlns:android=\"" + ANDROID + "\"";
            String declaration = "\n    <uses-permission" + prefix + " android:name=\"android.permission." + permission + "\" />";
            String updated = tag.group().endsWith("/>")
                ? xml.substring(0, tag.end()-2) + ">" + declaration + "\n</manifest>" + xml.substring(tag.end())
                : xml.substring(0, tag.end()) + declaration + xml.substring(tag.end());
            if (!permissions(updated).contains(permission)) throw new IOException("Check the Android namespace.");
            return updated;
        }
        throw new IOException("Manifest root not found.");
    }

    private static final Pattern TOKENS = Pattern.compile(
        "//[^\\n]*|/\\*[\\s\\S]*?\\*/|(['\"\u0060])(?:\\\\.|(?!\\1)[^\\\\])*\\1|[\\w$]+|\\S");

    private static List<String> tokens(String source) {
        var result = new ArrayList<String>();
        var matcher = TOKENS.matcher(source);
        while (matcher.find()) {
            String value = matcher.group();
            if (!value.startsWith("//") && !value.startsWith("/*")) result.add(value);
        }
        return result;
    }

    static boolean hasPlugin(String source) {
        for (String token : tokens(source)) {
            if (token.length() > 2 && Set.of(PLUGIN, "react-native-worklets/plugin")
                    .contains(token.substring(1, token.length()-1))) return true;
        }
        return false;
    }

    static String addPlugin(String source) throws IOException {
        if (hasPlugin(source)) return source;
        var matcher = TOKENS.matcher(source);
        String last = "";
        int object = -1, brackets = 0;
        boolean plugins = false;
        while (matcher.find()) {
            String token = matcher.group();
            if (token.startsWith("//") || token.startsWith("/*")) continue;
            if (brackets > 0) {
                if (token.equals("[")) brackets++;
                if (token.equals("]") && --brackets == 0) {
                    String separator = last.equals("[") || last.equals(",") ? "" : ", ";
                    return source.substring(0, matcher.start()) + separator + "'" + PLUGIN + "'" + source.substring(matcher.start());
                }
            } else if (token.equals("{") && (last.equals("=") || last.equals("return"))) {
                object = matcher.end();
            } else if (token.equals("plugins") || token.equals("'plugins'") || token.equals("\"plugins\"")) {
                plugins = true;
            } else if (plugins && !token.equals(":")) {
                if (!token.equals("[") || !last.equals(":")) break;
                brackets = 1;
            }
            last = token;
        }
        if (plugins || object < 0) throw new IOException("Dynamic Babel config. Add '" + PLUGIN + "' last in plugins manually.");
        return source.substring(0, object) + "\n  plugins: ['" + PLUGIN + "']," + source.substring(object);
    }

    private record Fix(String permission) implements LocalQuickFix {
        @Override public @NotNull String getFamilyName() {
            return permission == null ? "Add Reanimated Babel plugin" : "Declare android.permission." + permission;
        }
        @Override public boolean startInWriteAction() { return false; }

        @Override public void applyFix(@NotNull Project project, @NotNull ProblemDescriptor descriptor) {
            var file = descriptor.getPsiElement().getContainingFile();
            var root = file.getVirtualFile().getParent();
            String path = permission == null ? BABEL : MANIFEST;
            var target = root.findFileByRelativePath(path);
            try {
                if (target == null && permission != null) throw new IOException("Manifest no longer exists.");
                if (target != null && (target.getCanonicalFile() == null || !VfsUtilCore.isAncestor(root, target.getCanonicalFile(), true) || !target.isWritable()))
                    throw new IOException("Configuration must be a writable project file.");
                String before = target == null ? "" : text(target);
                String after = target == null ? "module.exports = {\n  presets: ['" +
                    (ReactNativeWorkspace.of(project).isExpo() ? "babel-preset-expo" : "module:@react-native/babel-preset") +
                    "'],\n  plugins: ['" + PLUGIN + "'],\n};\n"
                    : permission == null ? addPlugin(before) : addPermission(before, permission);
                if (before.equals(after)) return;
                WriteCommandAction.writeCommandAction(project).withName(getFamilyName()).run(() -> {
                    if (target == null) VfsUtil.saveText(root.createChildData(this, path), after);
                    else {
                        var doc = FileDocumentManager.getInstance().getDocument(target);
                        if (doc == null || !doc.getText().equals(before)) throw new IOException("Configuration changed. Retry the fix.");
                        doc.setText(after);
                    }
                });
                DaemonCodeAnalyzer.getInstance(project).restart(file);
            } catch (IOException ex) {
                Messages.showErrorDialog(project, ex.getMessage(), getFamilyName());
            }
        }
    }
}
