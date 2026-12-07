package dev.nativecore.ide;

import com.intellij.codeInsight.daemon.LineMarkerInfo;
import com.intellij.codeInsight.daemon.LineMarkerProvider;
import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.openapi.util.IconLoader;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.impl.source.tree.LeafPsiElement;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import javax.swing.*;

/**
 * Adds clickable gutter ▶ icons for npm scripts in package.json and 📱 route preview icons on Expo Router screens.
 */
public final class ReactNativeLineMarkerProvider implements LineMarkerProvider {
    @Override
    public @Nullable LineMarkerInfo<?> getLineMarkerInfo(@NotNull PsiElement element) {
        if (!(element instanceof LeafPsiElement) || element.getFirstChild() != null) {
            return null;
        }
        PsiFile file = element.getContainingFile();
        if (file == null || file.getVirtualFile() == null) return null;

        String name = file.getName();
        String path = file.getVirtualFile().getPath().replace('\\', '/');

        if ("package.json".equals(name)) {
            return packageScriptMarker(element);
        }
        if (isExpoRouteScreen(path, name) && isScreenDefaultExportToken(element)) {
            String routeUrl = resolveExpoRouteUrl(path);
            Icon icon = IconLoader.getIcon("/icons/smartphone.svg", ReactNativeLineMarkerProvider.class);
            return new LineMarkerInfo<>(
                element,
                element.getTextRange(),
                icon,
                el -> "Preview / Open route " + routeUrl + " in Running Devices",
                (e, el) -> {
                    var project = el.getProject();
                    var session = NativeCoreProjectService.get(project);
                    session.previewRoute(routeUrl);
                    String serial = session.serial();
                    if (!serial.isBlank()) {
                        session.run(b -> b.projectInfo().thenCompose(info -> {
                            String scheme = info.scheme().isBlank() ? "myapp" : info.scheme();
                            String rel = routeUrl.startsWith("/") ? routeUrl.substring(1) : routeUrl;
                            return b.action("deep_link", serial, scheme + "://" + rel);
                        }));
                    }
                },
                GutterIconRenderer.Alignment.LEFT,
                () -> "Preview Expo Route"
            );
        }
        return null;
    }

    private static @Nullable LineMarkerInfo<?> packageScriptMarker(@NotNull PsiElement element) {
        String raw = element.getText();
        if (raw == null || raw.length() < 3 || !raw.startsWith("\"") || !raw.endsWith("\"")) {
            return null;
        }
        PsiElement parent = element.getParent();
        if (parent == null || parent.getParent() == null || parent.getParent().getParent() == null) {
            return null;
        }
        // Check that this string property sits inside "scripts": { "<name>": "..." } without needing JSON plugin classes.
        String propertyText = parent.getParent().getText();
        String scriptsBlockText = parent.getParent().getParent().getText();
        if (!propertyText.trim().startsWith(raw + ":") && !propertyText.trim().startsWith(raw + " :")) {
            return null;
        }
        PsiElement maybeScriptsProp = parent.getParent().getParent().getParent();
        if (maybeScriptsProp == null || !maybeScriptsProp.getText().trim().startsWith("\"scripts\"")) {
            return null;
        }
        String scriptName = raw.substring(1, raw.length() - 1);
        if (scriptName.isBlank() || scriptName.equals("scripts") || scriptsBlockText.isEmpty()) {
            return null;
        }

        Icon icon = IconLoader.getIcon("/icons/play.svg", ReactNativeLineMarkerProvider.class);
        return new LineMarkerInfo<>(
            element,
            element.getTextRange(),
            icon,
            el -> "Run 'npm run " + scriptName + "'",
            (e, el) -> {
                var session = NativeCoreProjectService.get(el.getProject());
                session.showConsole();
                session.run(b -> b.action("npm_script", "", scriptName));
            },
            GutterIconRenderer.Alignment.LEFT,
            () -> "Run npm script " + scriptName
        );
    }

    private static boolean isExpoRouteScreen(String path, String name) {
        if (!(name.endsWith(".tsx") || name.endsWith(".jsx") || name.endsWith(".ts") || name.endsWith(".js"))) {
            return false;
        }
        if (name.startsWith("_") || name.startsWith("+") || name.endsWith(".d.ts")) {
            return false;
        }
        return path.contains("/app/") || path.contains("/src/app/");
    }

    private static boolean isScreenDefaultExportToken(PsiElement element) {
        if (!"default".equals(element.getText())) return false;
        PsiElement parent = element.getParent();
        String ctx = parent != null ? parent.getText() : "";
        return ctx.contains("export");
    }

    static String resolveExpoRouteUrl(String fullPath) {
        int idx = fullPath.indexOf("/src/app/");
        int offset = 9;
        if (idx < 0) {
            idx = fullPath.indexOf("/app/");
            offset = 5;
        }
        if (idx < 0) return "/";
        String rel = fullPath.substring(idx + offset);
        rel = rel.replaceAll("\\.(tsx|jsx|ts|js)$", "");
        String[] parts = rel.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (p.isEmpty() || (p.startsWith("(") && p.endsWith(")"))) continue;
            if (i == parts.length - 1 && ("index".equals(p) || "_layout".equals(p))) continue;
            sb.append('/').append(p);
        }
        return sb.isEmpty() ? "/" : sb.toString();
    }
}
