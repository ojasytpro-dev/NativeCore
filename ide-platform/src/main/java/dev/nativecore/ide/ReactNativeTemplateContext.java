package dev.nativecore.ide;

import com.intellij.codeInsight.template.TemplateActionContext;
import com.intellij.codeInsight.template.TemplateContextType;
import org.jetbrains.annotations.NotNull;

import java.util.Locale;
import java.util.Set;

public final class ReactNativeTemplateContext extends TemplateContextType {
    private static final Set<String> EXTENSIONS = Set.of("ts", "tsx", "js", "jsx");

    public ReactNativeTemplateContext() { super("React Native and Expo"); }

    @Override public boolean isInContext(@NotNull TemplateActionContext context) {
        String name = context.getFile().getName();
        int dot = name.lastIndexOf('.');
        return dot >= 0 && EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }
}
