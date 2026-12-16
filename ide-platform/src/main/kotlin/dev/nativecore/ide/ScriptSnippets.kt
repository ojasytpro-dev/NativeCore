package dev.nativecore.ide

import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.codeInsight.template.TemplateManager

/** Local BASIC lookup entries also work while TypeScript is loading the project. */
internal object ScriptSnippets {
    private data class Snippet(val key: String, val description: String, val body: String,
                               val jsx: Boolean = false, val imports: List<String> = emptyList())

    private val hooks = listOf("useState", "useEffect", "useMemo", "useCallback", "useRef", "useContext",
        "useReducer", "useLayoutEffect")
    private val components = listOf("View", "Text", "TextInput", "Image", "Pressable", "TouchableOpacity",
        "ScrollView", "FlatList", "SafeAreaView", "ActivityIndicator", "Button", "Modal", "Switch")
    private val modules = buildMap {
        hooks.forEach { put(it, "react") }
        (components + listOf("StyleSheet", "Alert", "Platform", "Dimensions", "Keyboard", "Animated"))
            .forEach { put(it, "react-native") }
    }
    private val snippets = listOf(
        Snippet("rnfe", "React Native functional component",
            "export default function Screen() {\n  return (\n    <View>\n      <Text>|</Text>\n    </View>\n  );\n}",
            true, listOf("View", "Text")),
        Snippet("rnf", "React Native arrow component",
            "const Screen = () => (\n  <View>|</View>\n);\n\nexport default Screen;", true, listOf("View")),
        Snippet("rnview", "View", "<View>|</View>", true, listOf("View")),
        Snippet("rntext", "Text", "<Text>|</Text>", true, listOf("Text")),
        Snippet("rnpress", "Pressable", "<Pressable onPress={() => {}}>|</Pressable>", true, listOf("Pressable")),
        Snippet("rnstyles", "StyleSheet.create", "const styles = StyleSheet.create({\n  |\n});", imports=listOf("StyleSheet")),
        Snippet("useState", "State hook", "const [value, setValue] = useState(|);", imports=listOf("useState")),
        Snippet("useEffect", "Effect hook", "useEffect(() => {\n  |\n}, []);", imports=listOf("useEffect")),
        Snippet("useMemo", "Memoized value", "const value = useMemo(() => |, []);", imports=listOf("useMemo")),
        Snippet("clg", "Log to console", "console.log(|);"),
        Snippet("imp", "Named import", "import { | } from '';")
    )

    fun contribute(parameters: CompletionParameters, result: CompletionResultSet) {
        val prefix = result.prefixMatcher.prefix
        val start = parameters.offset - prefix.length
        val doc = parameters.editor.document
        if (start !in 0..doc.textLength) return
        val jsx = parameters.originalFile.virtualFile.extension in setOf("tsx", "jsx", "js")
        val text = doc.immutableCharSequence
        if (jsx && start > 0 && text[start-1].isWhitespace()) {
            val before = text.subSequence(maxOf(0,start-12288),start).toString()
            val after = text.subSequence(start,minOf(start+512,doc.textLength)).toString()
            for ((attributes, binding) in StateBindings.options(before,after)) {
                if (!result.prefixMatcher.prefixMatches(attributes)) continue
                result.addElement(LookupElementBuilder.create(attributes)
                    .withTypeText("Bind " + binding.name, true)
                    .withInsertHandler { context, _ ->
                        context.setAddCompletionChar(false)
                        addImports(context, listOf(binding.component))
                    })
            }
        }
        if (prefix.isEmpty()) return
        val line = doc.charsSequence.subSequence(doc.getLineStartOffset(doc.getLineNumber(start)), start)
        if (line.isNotBlank()) return
        val local = if (jsx && prefix.startsWith("rn", ignoreCase=true)) {
            val before = text.subSequence(maxOf(0,start-12288),start).toString()
            listOf("TextInput","Switch").flatMap { component ->
                StateBindings.available(before,component).map { binding ->
                    val key = if (component == "TextInput") "rnfield" else "rnswitch"
                    Snippet(key, "Bind $component to " + binding.name,
                        "<$component " + binding.attributes + " />|", true, listOf(component))
                }
            }
        } else emptyList()
        for (snippet in local + snippets) {
            if (snippet.jsx && !jsx || !result.prefixMatcher.prefixMatches(snippet.key)) continue
            result.addElement(LookupElementBuilder.create(snippet, snippet.key)
                .withTailText("  " + snippet.description, true).withTypeText("Snippet")
                .withInsertHandler { context, _ ->
                    context.setAddCompletionChar(false)
                    val editor = context.editor
                    val offset = context.startOffset
                    context.document.deleteString(offset, context.tailOffset)
                    editor.caretModel.moveToOffset(offset)
                    addImports(context, snippet.imports)
                    val manager = TemplateManager.getInstance(context.project)
                    val template = manager.createTemplate("", "NativeCore")
                    template.addTextSegment(snippet.body.substringBefore('|'))
                    template.addEndVariable()
                    template.addTextSegment(snippet.body.substringAfter('|'))
                    template.isToReformat = false
                    manager.startTemplate(editor, template)
                })
        }
    }

    private val tag = Regex("""<([A-Z]\w*)\s[^<>]*$""")
    private val symbolContext = Regex("""(?:^|[\s(<={,])$""")

    fun fallback(source: String, result: CompletionResultSet, seen: MutableSet<String>) {
        val prefix = result.prefixMatcher.prefix
        val component = tag.find(source)?.groupValues?.get(1)
        val props = component in components && source.lastOrNull()?.isWhitespace() == true
        val supplied = if (props) Regex("""\b(\w+)\s*=""").findAll(source.substringAfterLast('<'))
            .map { it.groupValues[1] }.toSet() else emptySet()
        if (!props && (prefix.isEmpty() || !symbolContext.containsMatchIn(source))) return
        val names = when {
            props -> listOf("style", "onLayout", "testID", "accessible", "accessibilityLabel", "nativeID") +
                if (component == "TextInput") listOf("value", "onChangeText", "keyboardType", "placeholder",
                    "autoCapitalize", "secureTextEntry", "multiline", "onSubmitEditing") else emptyList()
            source.endsWith("<") -> components
            else -> modules.keys
        }
        for (name in names) {
            if (name in supplied || !result.prefixMatcher.prefixMatches(name) || !seen.add(name)) continue
            var item = LookupElementBuilder.create(name).withTypeText(if (props) "JSX prop" else modules[name])
            item = item.withInsertHandler { context, _ ->
                addImports(context, listOf(if (props) requireNotNull(component) else name))
            }
            result.addElement(item)
        }
    }

    private fun addImports(context: InsertionContext, names: List<String>) = addImports(context.editor, names)

    fun addImports(editor: com.intellij.openapi.editor.Editor, names: List<String>) {
        if (names.isEmpty()) return
        val doc = editor.document
        val edits = importEdits(doc.text, names)
        var caret = editor.caretModel.offset
        for ((at, content) in edits.sortedByDescending { it.first }) {
            doc.insertString(at, content)
            if (at <= caret) caret += content.length
        }
        if (edits.isNotEmpty()) editor.caretModel.moveToOffset(caret)
    }

    private val named = Regex("""(?m)^[ \t]*import[ \t]+(?:\w+[ \t]*,[ \t]*)?\{([^{}]*)\}\s*from\s*['"]([^'"]+)['"]""")

    fun importEdits(text: String, names: List<String>): List<Pair<Int,String>> {
        val edits = mutableListOf<Pair<Int,String>>()
        val fresh = StringBuilder()
        for ((module, symbols) in missing(text,names)) {
            val group = named.findAll(text).firstOrNull {
                it.groupValues[2] == module && it.groupValues[1].isNotBlank() &&
                    !it.groupValues[1].contains('/') && !it.groupValues[1].contains("type ")
            }?.groups?.get(1)
            if (group == null) {
                fresh.append("import { "+symbols.joinToString(", ")+" } from '$module';\n")
            } else {
                val existing = group.value.trimEnd()
                val separator = if ('\n' in existing) "\n" + existing.substringAfterLast('\n').takeWhile { it.isWhitespace() } else " "
                val comma = if (existing.endsWith(',')) "" else ","
                val trailing = if (existing.endsWith(',')) "," else ""
                edits.add((group.range.first + existing.length) to
                    (comma + separator + symbols.joinToString("," + separator) + trailing))
            }
        }
        if (fresh.isNotEmpty()) edits.add((preamble.find(text)?.value?.length ?: 0) to fresh.toString())
        return edits
    }

    private val preamble = Regex("""\A(?:(?:#![^\n]*|[ \t]*['"]use (?:client|server|strict)['"];?[ \t]*)\n)+""")
    private val bindings = Regex("""(?m)^\s*import\s+(?!type\b)([^;'"]+?)\s+from\s+['"]""")

    private fun missing(text: String, names: List<String>): Map<String,List<String>> {
        val bound = bindings.findAll(text).flatMap { statement ->
            statement.groupValues[1].split(',', '{', '}').map { it.trim().substringAfterLast(" as ") }
        }.toSet()
        return names.distinct().filter { name ->
            name !in bound && !Regex("""\b(?:const|let|var|function|class)\s+$name\b""").containsMatchIn(text)
        }.groupBy { modules.getValue(it) }
    }
}
