package dev.nativecore.ide;

import com.intellij.ide.IconProvider;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.util.IconLoader;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import javax.swing.*;

/**
 * Provides React Native and Expo specific icons across Project View trees and Editor tabs.
 */
public final class ReactNativeIconProvider extends IconProvider implements DumbAware {
    @Override
    public @Nullable Icon getIcon(@NotNull PsiElement element, int flags) {
        if (element instanceof PsiDirectory dir) {
            String name = dir.getName();
            if ("android".equals(name)) {
                return IconLoader.getIcon("/icons/android.svg", ReactNativeIconProvider.class);
            }
            if ("app".equals(name) && dir.getVirtualFile() != null) {
                String p = dir.getVirtualFile().getPath().replace('\\', '/');
                if (p.endsWith("/app") || p.endsWith("/src/app")) {
                    return IconLoader.getIcon("/icons/route-screen.svg", ReactNativeIconProvider.class);
                }
            }
            return null;
        }
        if (!(element instanceof PsiFile file) || file.getVirtualFile() == null) {
            return null;
        }
        String name = file.getName();
        String path = file.getVirtualFile().getPath().replace('\\', '/');

        return switch (name) {
            case "app.json", "eas.json" ->
                IconLoader.getIcon("/icons/file-json.svg", ReactNativeIconProvider.class);
            case "app.config.ts" ->
                IconLoader.getIcon("/icons/file-ts.svg", ReactNativeIconProvider.class);
            case "app.config.js" ->
                IconLoader.getIcon("/icons/file-js.svg", ReactNativeIconProvider.class);
            case "package.json" ->
                IconLoader.getIcon("/icons/package.svg", ReactNativeIconProvider.class);
            case "metro.config.js", "metro.config.ts", "babel.config.js", "tailwind.config.js", "tailwind.config.ts" ->
                IconLoader.getIcon("/icons/settings.svg", ReactNativeIconProvider.class);
            case "_layout.tsx", "_layout.jsx", "_layout.ts", "_layout.js" ->
                IconLoader.getIcon("/icons/route-screen.svg", ReactNativeIconProvider.class);
            default -> {
                if ((path.contains("/app/") || path.contains("/src/app/"))
                        && (name.endsWith(".tsx") || name.endsWith(".jsx"))) {
                    yield IconLoader.getIcon("/icons/route-screen.svg", ReactNativeIconProvider.class);
                }
                if (name.endsWith(".tsx")) {
                    yield IconLoader.getIcon("/icons/file-tsx.svg", ReactNativeIconProvider.class);
                }
                if (name.endsWith(".ts")) {
                    yield IconLoader.getIcon("/icons/file-ts.svg", ReactNativeIconProvider.class);
                }
                if (name.endsWith(".jsx") || name.endsWith(".js")) {
                    yield IconLoader.getIcon("/icons/file-js.svg", ReactNativeIconProvider.class);
                }
                yield null;
            }
        };
    }
}
