package dev.nativecore.ide

import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.editorActions.TypedHandlerDelegate
import com.intellij.codeInsight.editorActions.enter.EnterHandlerDelegate
import com.intellij.codeInsight.editorActions.enter.EnterHandlerDelegateAdapter
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiFile
import org.jetbrains.plugins.textmate.language.syntax.lexer.TextMateElementType

private val scripts = setOf("ts", "tsx", "js", "jsx", "mjs", "cjs")
private val voidTags = setOf("area", "base", "br", "col", "embed", "hr", "img", "input",
    "link", "meta", "param", "source", "track", "wbr")
private val tagName = Regex("""[A-Za-z_$][\w$.:-]*""")
private fun PsiFile.jsx() = name.endsWith(".tsx") || name.endsWith(".jsx")

// Registered last, just before IntelliJ's word collector. LSP4IJ, snippets and
// NativeWind have already contributed; don't scan the buffer for unrelated words.
class ScriptCompletionFilter : CompletionContributor(), DumbAware {
    override fun fillCompletionVariants(parameters: CompletionParameters, result: CompletionResultSet) {
        if (parameters.completionType == CompletionType.BASIC &&
            parameters.originalFile.virtualFile?.extension in scripts) result.stopHere()
    }
}

private data class Tag(val start: Int, val name: String)

// Reuse the editor's incremental lexer so quotes, comments, generic types and
// comparisons inside JSX expressions cannot be mistaken for delimiters.
private fun Editor.openTagBefore(offset: Int, parent: Boolean = false): Tag? {
    if (offset <= 0) return null
    val text = document.charsSequence
    val it = highlighter.createIterator(offset - 1)
    var depth = 0
    var selfClosing = false
    while (!it.atEnd() && offset - it.start <= 65536) {
        val scope = (it.tokenType as? TextMateElementType)?.scope?.scopeName.toString()
        if (scope.startsWith("punctuation.definition.tag.end")) {
            selfClosing = text[it.start] == '/'
            if (!parent && (selfClosing || it.end != offset)) return null
        } else if (scope.startsWith("punctuation.definition.tag.begin")) {
            val closing = text.getOrNull(it.start + 1) == '/'
            val name = tagName.matchAt(text, it.start + if (closing) 2 else 1)?.value ?: ""
            when {
                closing -> if (parent) depth++ else return null
                selfClosing || name in voidTags -> if (!parent) return null
                depth > 0 -> depth--
                else -> return Tag(it.start, name)
            }
            selfClosing = false
        } else if (!parent && it.end == offset) return null
        it.retreat()
    }
    return null
}

class JsxTypedHandler : TypedHandlerDelegate() {
    override fun checkAutoPopup(c: Char, project: Project, editor: Editor, file: PsiFile): Result {
        if (file.virtualFile?.extension !in scripts) return Result.CONTINUE
        val pos = editor.caretModel.offset
        val text = editor.document.charsSequence
        if (c == '/' && text.getOrNull(pos - 1) == '<' && file.jsx()) return Result.STOP
        if (c == ' ') {
            if (!file.jsx()) return Result.CONTINUE
            // At this point the space has not been inserted and TextMate may
            // still lex the incomplete tag as an operator and identifier.
            var i = pos
            while (i > 0 && (text[i-1].isLetterOrDigit() || text[i-1] in "_$.:-")) i--
            if (i == pos || text.getOrNull(i-1) != '<') return Result.CONTINUE
        } else if (c !in ".</\"'@") return Result.CONTINUE
        AutoPopupController.getInstance(project).scheduleAutoPopup(editor)
        return Result.STOP
    }

    override fun charTyped(c: Char, project: Project, editor: Editor, file: PsiFile): Result {
        if ((c != '>' && c != '/') || !file.jsx()) return Result.CONTINUE
        val pos = editor.caretModel.offset
        val doc = editor.document
        val text = doc.charsSequence
        if (c == '/' && text.getOrNull(pos - 2) != '<') return Result.CONTINUE
        val tag = if (c == '>') editor.openTagBefore(pos) else editor.openTagBefore(pos - 2, true)
        if (tag == null) return Result.CONTINUE
        val suffix = tag.name + ">"
        val close = if (c == '/') suffix else "</" + suffix
        if (!text.startsWith(close, pos)) doc.insertString(pos, close)
        editor.caretModel.moveToOffset(if (c == '/') pos + close.length else pos)
        return Result.STOP
    }
}

class JsxEnterHandler : EnterHandlerDelegateAdapter() {
    override fun preprocessEnter(file: PsiFile, editor: Editor, caretOffset: Ref<Int>,
        caretAdvance: Ref<Int>, dataContext: DataContext, originalHandler: EditorActionHandler?): EnterHandlerDelegate.Result {
        val pos = caretOffset.get()
        val doc = editor.document
        val text = doc.charsSequence
        if (!file.jsx() || text.getOrNull(pos - 1) != '>' || !text.startsWith("</", pos))
            return EnterHandlerDelegate.Result.Continue
        val tag = editor.openTagBefore(pos) ?: return EnterHandlerDelegate.Result.Continue
        if (!text.startsWith("</" + tag.name + ">", pos)) return EnterHandlerDelegate.Result.Continue
        val line = doc.getLineStartOffset(doc.getLineNumber(tag.start))
        val base = text.subSequence(line, tag.start).takeWhile { it == ' ' || it == '\t' }.toString()
        val indent = com.intellij.application.options.CodeStyle.getIndentOptions(file)
        val inner = "\n" + base + if (indent.USE_TAB_CHARACTER) "\t" else " ".repeat(indent.INDENT_SIZE)
        doc.insertString(pos, inner + "\n" + base)
        editor.caretModel.moveToOffset(pos + inner.length)
        return EnterHandlerDelegate.Result.Stop
    }
}
