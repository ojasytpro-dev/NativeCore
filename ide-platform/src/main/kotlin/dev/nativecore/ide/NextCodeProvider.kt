package dev.nativecore.ide

import com.intellij.codeInsight.inline.completion.*
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionColorTextElement
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionElement
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionVariant
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.util.Key
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSuggestion
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager


class NextCodeProvider : InlineCompletionProvider {
    override val id = InlineCompletionProviderID("NativeCore.NextCode")

    override val insertHandler = object : InlineCompletionInsertHandler {
        override fun afterInsertion(environment: InlineCompletionInsertEnvironment, elements: List<InlineCompletionElement>) {
            val editor = environment.editor
            val inserted = editor.document.getText(environment.insertedRange)
            if (inserted.startsWith("<TextInput") && "onChangeText={" in inserted)
                ScriptSnippets.addImports(editor, listOf("TextInput"))
            if (inserted.startsWith("<Switch") && "onValueChange={" in inserted)
                ScriptSnippets.addImports(editor, listOf("Switch"))
        }
    }

    override fun isEnabled(event: InlineCompletionEvent): Boolean {
        val editor = when (event) {
            is InlineCompletionEvent.DocumentChange -> event.editor
            is InlineCompletionEvent.DirectCall -> event.editor
            // A vtsls popup with no matches may close just after typing a space.
            is InlineCompletionEvent.LookupCancelled ->
                if (event.event.isCanceledExplicitly) return false else event.editor
            else -> return false
        }
        return !editor.isViewer && editor.caretModel.caretCount == 1 &&
            FileDocumentManager.getInstance().getFile(editor.document)?.extension in scriptTypes
    }

    override suspend fun getSuggestion(request: InlineCompletionRequest): InlineCompletionSuggestion {
        val editor = request.editor
        val project = editor.project ?: return variants(emptyList())
        val stamp = request.document.modificationStamp
        delay(140)
        val input = readAction {
            if (editor.isDisposed || project.isDisposed || !TrustedProjects.isProjectTrusted(project) ||
                LookupManager.getActiveLookup(editor) != null) return@readAction null
            val doc = request.document
            val offset = request.endOffset
            if (stamp != doc.modificationStamp || offset !in 1..doc.textLength) return@readAction null
            val text = doc.immutableCharSequence
            val prefix = text.subSequence(maxOf(0,offset-12288),offset).toString()
            val suffix = text.subSequence(offset,minOf(text.length,offset+768)).toString()
            val imports = ScriptContext.imports(text.take(8192).toString())
            val props = editor.getUserData(ScriptContext.props).orEmpty()
            val context = project.getService(SymbolCache::class.java)
            val line = doc.getLineNumber(offset)
            val uri = FileDocumentManager.getInstance().getFile(doc)?.toNioPath()?.toUri()?.toASCIIString()
            val owner = context.enclosing(uri, line)
            ScriptContext.Input(prefix, suffix, imports, context.libraries, owner,
                ScriptIntelligence.changes(editor), props)
        } ?: return variants(emptyList())
        val service = project.getService(PredictionService::class.java)
        service.start()
        val scores = runInterruptible(Dispatchers.IO) {
            service.predict(input.prompt(), System.nanoTime()+15_000_000L)
        }
        coroutineContext.ensureActive()
        val options = ScriptContext.suggestions(input, scores)
        return readAction {
            if (editor.isDisposed || stamp != request.document.modificationStamp ||
                LookupManager.getActiveLookup(editor) != null || editor.caretModel.offset != request.endOffset)
                variants(emptyList()) else variants(options)
        }
    }

    private fun variants(options: List<String>) = object : InlineCompletionSuggestion {
        override suspend fun getVariants() = options.take(3).map { text ->
            InlineCompletionVariant.build {
                emit(InlineCompletionColorTextElement(text) { editor ->
                    editor.colorsScheme.getAttributes(ghost).foregroundColor ?: editor.colorsScheme.defaultForeground
                })
            }
        }
    }

    private companion object {
        val ghost = TextAttributesKey.createTextAttributesKey("INLAY_TEXT_WITHOUT_BACKGROUND")
        val scriptTypes = setOf("js", "ts", "jsx", "tsx", "mjs", "cjs")
    }
}

internal object ScriptContext {
    val props = Key.create<java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>>("nativecore.resolved.props")
    private val opening = Regex("""<([A-Z]\w*)\s[^<>]*$""")
    private val importsPattern = Regex("""(?m)^import\s+[^;]*?\s+from\s+['"][^'"]+['"]""")

    fun imports(text: String) = importsPattern.findAll(text).take(24).joinToString("\n") { it.value }

    fun record(parameters: CompletionParameters, label: String) {
        val editor = parameters.editor
        val doc = editor.document
        val end = parameters.offset.coerceAtMost(doc.textLength)
        val tag = opening.find(doc.charsSequence.subSequence(maxOf(0,end-512),end))?.groupValues?.get(1) ?: return
        val existing = editor.getUserData(props) ?: java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
            .also { editor.putUserData(props, it) }
        existing.computeIfAbsent(tag) { java.util.concurrent.ConcurrentHashMap.newKeySet() }.add(label.removeSuffix("?"))
    }

    data class Input(val prefix: String, val suffix: String, val imports: String, val libraries: String,
                     val owner: String, val changes: String, val resolved: Map<String, Set<String>>) {
        fun prompt(): String {
            val tag = opening.find(prefix.takeLast(512))?.groupValues?.get(1) ?: "TextInput"
            val fields = resolved[tag].orEmpty().take(12).joinToString(" ")
            // Bound each region separately so the native 128-token window retains compiler context.
            fun pack(text: String, limit: Int, tail: Boolean = false): String {
                val tokens = Regex("""[\w$]+|[^\w\s]""").findAll(text).map { it.value }
                return if (tail) tokens.toList().takeLast(limit).joinToString(" ")
                       else tokens.take(limit).joinToString(" ")
            }
            return "<|fim_prefix|>" + pack(libraries, 15) + " " + pack(imports, 16) + " " +
                pack(owner, 8) + " " + pack(fields, 12) + " " + pack(changes, 12) + " " +
                pack(prefix.takeLast(160), 30, true) + "<|fim_suffix|>" + pack(suffix, 16) + "<|fim_middle|>"
        }
    }

    fun suggestions(input: Input, scores: Map<String, Double>): List<String> {
        val before = input.prefix
        val after = input.suffix.substringBefore('\n')
        val line = before.substringAfterLast('\n')
        val result = mutableListOf<String>()
        NextCode.suggest(before, after)?.let(result::add)
        if (line.isBlank() && after.isBlank() && input.suffix.trimStart().startsWith("</")) {
            for (component in listOf("TextInput", "Switch")) {
                val imported = Regex("""(?s)import\s*\{[^}]*\b$component\b(?!\s+as\b)[^}]*}\s*from\s*['"]react-native['"]""")
                    .containsMatchIn(input.imports)
                if (!imported && ("react-native@" !in input.libraries || component in input.imports)) continue
                val fields = input.resolved[component]
                val bindings = StateBindings.available(before,component).sortedByDescending {
                    it.name in input.changes || it.setter in input.changes
                }
                for (binding in bindings) {
                    if (fields != null && !fields.containsAll(listOf(binding.valueProp,binding.changeProp))) continue
                    if (Regex("""\bvalue\s*=\s*\{\s*${Regex.escape(binding.name)}\s*}""").containsMatchIn(before + input.suffix)) continue
                    val props = binding.attributes.replace(" ", "\n$line  ")
                    result.add("<$component\n$line  $props\n$line/>")
                    result.add("<$component " + binding.attributes + " />")
                }
            }
        }
        // The shipped GRU scores symbols, not arbitrary code. Only offer known bindings or
        // properties returned by vtsls, and never duplicate text already after the caret.
        val tag = opening.find(before.takeLast(512))?.groupValues?.get(1)
        val partial = line.takeLastWhile { it.isLetterOrDigit() || it == '_' }
        if (partial.isNotEmpty() && after.isBlank() && !line.trimStart().startsWith("//")) {
            val allowed = if (tag != null) input.resolved[tag].orEmpty()
                else input.imports.lineSequence().flatMap { statement ->
                    statement.removePrefix("import ").substringBefore(" from ").split(',', '{', '}')
                        .map { it.trim().substringAfterLast(" as ") }
                }.toSet()
            for ((word, probability) in scores) {
                if (word in allowed && word.startsWith(partial) && word.length > partial.length && probability > 0.02)
                    result.add(word.drop(partial.length))
            }
        }
        return result.distinct()
    }
}

internal object NextCode {
    private val state = Regex("""const\s+\[([a-zA-Z_]\w*),\s*(\w*)""")
    private val assigned = Regex("""const\s+\[([a-zA-Z_]\w*),\s*(\w+)]\s*=\s*([\w.]*)""")
    private val hook = Regex("""\b((?:React\.)?useState)\((false|true|0|''|""|null|\[\])\)(;?)""")
    private val field = Regex("""<TextInput\b[^<>]*\bvalue=\{(\w+)}[^<>]*\bonChangeText=\{(\w*)$""")
    private val declaration = Regex("""\bconst\s+\[(\w+),\s*(\w+)]\s*=\s*(?:React\.)?useState\b""")
    private val booleanName = Regex("""(?:is|has|can|should|show)[A-Z].*""")

    fun suggest(before: String, after: String): String? {
        val line = before.substringAfterLast('\n').trimStart()
        if (line.length !in 4..160 || line.startsWith("//") || line.startsWith("/*")) return null
        val previous = before.dropLast(line.length)
        state.matchEntire(line)?.let {
            if (after.trim() !in listOf("", "]")) return null
            val (name, prefix) = it.destructured
            return remainder("set" + name.replaceFirstChar(Char::uppercaseChar), prefix)
        }
        field.find(before.takeLast(512))?.let {
            if (after.isNotBlank() && !after.startsWith("}")) return null
            val (value, prefix) = it.destructured
            val setter = declaration.findAll(previous).lastOrNull { d -> d.groupValues[1] == value }
                ?.groupValues?.get(2) ?: return null
            return remainder(setter, prefix)
        }
        if (after.isNotBlank()) return null
        assigned.matchEntire(line)?.let {
            val (name, _, prefix) = it.destructured
            val example = hook.findAll(previous).lastOrNull()
            val call = example?.groupValues?.get(1) ?: when {
                Regex("""\buseState\b""").containsMatchIn(previous) -> "useState"
                Regex("""\bimport React\b""").containsMatchIn(previous) -> "React.useState"
                else -> return null
            }
            val initial = when {
                booleanName.matches(name) -> "false"
                name.endsWith("Count") || name == "count" -> "0"
                name.endsWith("Text") || name in listOf("name", "email", "query", "search") ->
                    if (example?.groupValues?.get(2) == "\"\"") "\"\"" else "''"
                else -> ""
            }
            return remainder(call + "(" + initial + ")" + (example?.groupValues?.get(3) ?: ""), prefix)
        }

        // Complete repeated code idioms, preferring frequency then the nearest example.
        // Restrict replay to short code lines without string literals or comments.
        if (line.length < 6 || line.none { it in ".(<={" }) return null
        val matches = previous.lineSequence().map { it.trim() }.filter {
            it.length in (line.length + 1)..160 && it.startsWith(line) &&
                it.none { c -> c in "\"'\u0060" } && "//" !in it && "/*" !in it
        }.toList()
        val counts = matches.groupingBy { it }.eachCount()
        val best = matches.asReversed().maxByOrNull { counts.getValue(it) } ?: return null
        return best.drop(line.length)
    }

    private fun remainder(value: String, prefix: String) =
        value.takeIf { it.startsWith(prefix) && it.length > prefix.length }?.drop(prefix.length)
}
