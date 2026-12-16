package dev.nativecore.ide;

import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.CustomShortcutSet;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.VirtualFile;
import javax.swing.KeyStroke;
import javax.swing.Timer;
import java.util.ArrayDeque;
import java.util.Map;

final class ScriptIntelligence implements DocumentListener {
    private static final Key<ScriptIntelligence> KEY = Key.create("nativecore.script.session");
    private final ArrayDeque<String> edits = new ArrayDeque<>();
    private final Timer refresh;

    private ScriptIntelligence(Editor editor, VirtualFile file) {
        var project = editor.getProject();
        refresh = new Timer(900, event -> {
            if (!editor.isDisposed() && !project.isDisposed() && file.isValid() && TrustedProjects.isProjectTrusted(project))
                project.getService(SymbolCache.class).update(project,file);
        });
        refresh.setRepeats(false);
        refresh.start();
    }

    static void attach(Editor editor, VirtualFile file) {
        var session = new ScriptIntelligence(editor,file);
        editor.putUserData(KEY,session);
        editor.getDocument().addDocumentListener(session);
        String mod = SystemInfo.isMac ? "meta" : "ctrl";
        Map.of("ShowIntentionActions",mod+" PERIOD","GotoDeclaration","F12",
               "GotoSymbol",mod+" P","NextInlineCompletionSuggestionAction","alt CLOSE_BRACKET")
            .forEach((id,key) -> {
                var action = ActionManager.getInstance().getAction(id);
                if (action != null) action.registerCustomShortcutSet(
                    new CustomShortcutSet(KeyStroke.getKeyStroke(key)),editor.getContentComponent());
            });
    }

    static void detach(Editor editor) {
        var session = editor.getUserData(KEY);
        if (session == null) return;
        session.refresh.stop();
        editor.getDocument().removeDocumentListener(session);
        editor.putUserData(KEY,null);
    }

    private static String clip(CharSequence text) {
        return text.subSequence(0,Math.min(96,text.length())).toString();
    }

    @Override public void documentChanged(DocumentEvent event) {
        if (edits.size()==3) edits.removeFirst();
        edits.addLast("-"+clip(event.getOldFragment())+" +"+clip(event.getNewFragment()));
        refresh.restart();
    }

    static String changes(Editor editor) {
        var session = editor.getUserData(KEY);
        return session == null ? "" : String.join("\n",session.edits);
    }
}
