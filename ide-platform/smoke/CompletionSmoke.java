import com.intellij.codeInsight.lookup.LookupElementBuilder;
import dev.nativecore.ide.CompletionPreferences;
import dev.nativecore.ide.NextCode;
import java.util.List;
import java.util.Objects;

/** Run with the staged IDE and ide-platform plugin on the classpath. */
public class CompletionSmoke {
    private static void check(String before, String after, String expected) {
        String result = NextCode.INSTANCE.suggest(before, after);
        if (!Objects.equals(result, expected)) throw new AssertionError(before + " -> " + result);
    }

    public static void main(String[] args) {
        check("const [query, ", "]", "setQuery");
        check("const [query, setQ", "]", "uery");
        check("const [query, ", "existing]", null);
        check("const [old, setOld] = React.useState(\"\");\nconst [email, setEmail] = ",
                "", "React.useState(\"\");");
        check("import {useState} from 'react';\nconst [isReady, setReady] = u", "", "seState(false)");
        check("const [query, changeQuery] = useState('');\n<TextInput value={query} onChangeText={",
                "}", "changeQuery");
        check("router.back();\nrouter.", "", "back();");
        check("router.push('private');\nrouter.", "", null);
        check("// const [foo, ", "", null);
        check("const [foo, setFoo] = ", "", null);

        var prefs = new CompletionPreferences();
        var layout = LookupElementBuilder.create("onLayout");
        var choices = prefs.forContext("<View ");
        if (choices.rank(layout, "onLayout", .1) != .1) throw new AssertionError("Cold ranking");
        prefs.loadState(new CompletionPreferences.History(List.of("old")));
        prefs.accepted(layout);
        var restored = new CompletionPreferences();
        restored.loadState(prefs.getState());
        if (restored.forContext("<View ").rank(layout, "onLayout", .1) <= .4)
            throw new AssertionError("Missing personalization");
        if (restored.forContext("<Text ").rank(layout, "onLayout", .1) != .1)
            throw new AssertionError("Leaked across components");
        choices.rank(layout, "onLayout", .1);
        for (int i=0; i<520; i++) prefs.accepted(layout);
        if (prefs.getState().getChoices().size() != 512 || prefs.getState().getChoices().contains("old"))
            throw new AssertionError("Unbounded history");
        System.out.println("Completion smoke passed");
    }
}
