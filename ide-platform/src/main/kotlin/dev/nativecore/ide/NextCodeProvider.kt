package dev.nativecore.ide

import com.intellij.codeInsight.inline.completion.*
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionGrayTextElement
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSingleSuggestion
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionSuggestion
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager

/** File-local continuations. No extra process, polling or network round trip per keystroke. */
class NextCodeProvider : InlineCompletionProvider {
    override val id = InlineCompletionProviderID("NativeCore.NextCode")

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
        val suffix = readAction {
            val project = request.editor.project ?: return@readAction null
            if (project.isDisposed || !TrustedProjects.isProjectTrusted(project)) return@readAction null
            val doc = request.document
            val offset = request.endOffset
            if (offset !in 1..doc.textLength) return@readAction null
            val end = doc.getLineEndOffset(doc.getLineNumber(offset))
            val text = doc.immutableCharSequence
            NextCode.suggest(text.subSequence(maxOf(0, offset - 12288), offset).toString(),
                text.subSequence(offset, minOf(offset + 160, end)).toString())
        }
        return InlineCompletionSingleSuggestion.build {
            if (!suffix.isNullOrBlank()) emit(InlineCompletionGrayTextElement(suffix))
        }
    }

    private companion object {
        val scriptTypes = setOf("js", "ts", "jsx", "tsx")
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
