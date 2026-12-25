import com.intellij.codeInsight.lookup.LookupElementBuilder;
import dev.nativecore.ide.CompletionPreferences;
import dev.nativecore.ide.NextCode;
import dev.nativecore.ide.ScriptSnippets;
import dev.nativecore.ide.ScriptContext;
import dev.nativecore.ide.StateBindings;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.Objects;

/** Run with the staged IDE and ide-platform plugin on the classpath. */
public class CompletionSmoke {
    private static void check(String before, String after, String expected) {
        String result = NextCode.INSTANCE.suggest(before, after);
        if (!Objects.equals(result, expected)) throw new AssertionError(before + " -> " + result);
    }

    private static void checkImport(String original, List<String> names, String expected) {
        var text = new StringBuilder(original);
        ScriptSnippets.INSTANCE.importEdits(original, names).stream()
            .sorted((a,b) -> b.getFirst().compareTo(a.getFirst()))
            .forEach(edit -> text.insert(edit.getFirst().intValue(), edit.getSecond()));
        if (!text.toString().equals(expected)) throw new AssertionError(text);
        if (!ScriptSnippets.INSTANCE.importEdits(expected, names).isEmpty()) throw new AssertionError("Duplicate import");
    }

    public static void main(String[] args) {
        var input = new ScriptContext.Input("const [email, setEmail] = useState('');\nreturn (<View>\n    ",
            "\n  </View>)", "import { TextInput } from 'react-native';", "expo@54", "Screen", "+email",
            Map.of("TextInput",Set.of("onChangeText","value")));
        var edits = ScriptContext.INSTANCE.suggestions(input, Map.of());
        if (edits.size()!=2 || !edits.get(0).equals("<TextInput\n      value={email}\n      onChangeText={setEmail}\n    />"))
            throw new AssertionError(edits);
        if (!input.prompt().contains("<|fim_suffix|>") || !input.prompt().endsWith("<|fim_middle|>"))
            throw new AssertionError(input.prompt());
        var invalid = new ScriptContext.Input(input.getPrefix(),input.getSuffix(),input.getImports(),"","","",
            Map.of("TextInput",Set.of("value")));
        if (!ScriptContext.INSTANCE.suggestions(invalid, Map.of()).isEmpty()) throw new AssertionError("Unsupported prop");
        var bindings = StateBindings.INSTANCE;
        String hooks = "const [email, changeEmail] = useState<string>('');\n"
            + "const [enabled, toggle] = React.useState(false);\n";
        if (!bindings.options(hooks+"<TextInput ", "/>").keySet().equals(Set.of("value={email} onChangeText={changeEmail}")))
            throw new AssertionError("Expected only string state");
        if (!bindings.options(hooks+"<Switch ", "/>").keySet().equals(Set.of("value={enabled} onValueChange={toggle}")))
            throw new AssertionError("Expected only boolean state");
        var switchInput = new ScriptContext.Input(hooks + "return (<View>\n  ", "\n</View>)",
            "import { Switch } from 'react-native';", "", "Screen", "+enabled", Map.of());
        if (!ScriptContext.INSTANCE.suggestions(switchInput, Map.of()).contains(
                "<Switch value={enabled} onValueChange={toggle} />"))
            throw new AssertionError("Missing Switch continuation");
        if (!bindings.options(hooks+"<Modal ", ">").containsKey("visible={enabled} onRequestClose={() => toggle(false)}"))
            throw new AssertionError("Missing modal close");
        if (!bindings.options(hooks+"<TextInput value={email} ", "/>").containsKey("onChangeText={changeEmail}"))
            throw new AssertionError("Missing matching setter");
        for (String before : List.of("<TextInput placeholder=\"enter ", "<TextInput {...props} ",
                "function Another() {\nreturn <TextInput ", "<TextInput value={other} ")) {
            if (!bindings.options(hooks+before, "/>").isEmpty()) throw new AssertionError(before);
        }
        if (!bindings.options(hooks+"<Switch ", "onValueChange={toggle} />").isEmpty())
            throw new AssertionError("Duplicate handler");
        checkImport("import { View } from 'react-native';", List.of("View","Text"),
            "import { View, Text } from 'react-native';");
        checkImport("import React, { useState } from 'react';", List.of("useState","useEffect"),
            "import React, { useState, useEffect } from 'react';");
        checkImport("import {\n  Text as Label,\n} from 'react-native';", List.of("Text"),
            "import {\n  Text as Label,\n  Text,\n} from 'react-native';");
        checkImport("const View = () => null", List.of("View"), "const View = () => null");
        checkImport("'use client';\n", List.of("Switch"), "'use client';\nimport { Switch } from 'react-native';\n");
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
