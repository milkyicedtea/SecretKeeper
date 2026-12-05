package org.cheek.secretkeeper

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.EditorActionHandler
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages

class CopyGuardHandler(private val original: EditorActionHandler) : EditorActionHandler() {
    override fun isEnabledForCaret(editor: Editor, caret: Caret, dataContext: DataContext?): Boolean =
        original.isEnabled(editor, caret, dataContext)

    override fun doExecute(editor: Editor, caret: Caret?, dataContext: DataContext?) {
        val guard = SecretKeeperSettings.getInstance().state.warnOnCopy
        if (guard && SecretMasker.getInstance().copiesSecret(editor) && !confirm(editor)) return
        original.execute(editor, caret, dataContext)
    }

    private fun confirm(editor: Editor): Boolean =
        MessageDialogBuilder.yesNo(
            "Copy Secret?",
            "The text you are copying contains a value SecretKeeper hides. Copy it to the clipboard anyway?",
        )
            .yesText("Copy")
            .noText("Cancel")
            .icon(Messages.getWarningIcon())
            .ask(editor.component)
}
