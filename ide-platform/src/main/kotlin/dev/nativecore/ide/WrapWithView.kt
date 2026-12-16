package dev.nativecore.ide

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFile

class WrapWithView : IntentionAction {
    override fun getText() = "Wrap with <View>"
    override fun getFamilyName() = "React Native"
    override fun startInWriteAction() = true
    override fun isAvailable(project: Project, editor: Editor, file: PsiFile): Boolean {
        if (file.virtualFile?.extension !in setOf("tsx", "jsx")) return false
        val selection = editor.selectionModel.selectedText?.trim() ?: return false
        return selection.startsWith("<") && selection.endsWith(">")
    }

    override fun invoke(project: Project, editor: Editor, file: PsiFile) {
        val selection = editor.selectionModel
        val text = selection.selectedText ?: return
        val doc = editor.document
        val start = selection.selectionStart
        val indent = doc.charsSequence.subSequence(doc.getLineStartOffset(doc.getLineNumber(start)), start)
            .takeWhile { it.isWhitespace() }
        val wrapped = "<View>\n$indent  " + text.replace("\n", "\n  ") + "\n$indent</View>"
        doc.replaceString(start, selection.selectionEnd, wrapped)
        selection.removeSelection()
        ScriptSnippets.addImports(editor, listOf("View"))
    }
}
