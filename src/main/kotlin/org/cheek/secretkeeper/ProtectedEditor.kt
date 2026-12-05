package org.cheek.secretkeeper

import com.intellij.ide.structureView.StructureViewBuilder
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.FileEditorProvider
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Condition
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.IdeFocusManager
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.components.JBPanelWithEmptyText
import java.awt.CardLayout
import javax.swing.JComponent
import javax.swing.JPanel

class ProtectedEditorProvider : FileEditorProvider, DumbAware {
    override fun accept(project: Project, file: VirtualFile): Boolean =
        ProtectionController.getInstance().effectiveMode() == ProtectionMode.BLUR &&
            !file.isDirectory && !file.fileType.isBinary && project.isProtectedFile(file)

    override fun createEditor(project: Project, file: VirtualFile): FileEditor =
        ProtectedTextEditor(project, file, TextEditorProvider.getInstance().createEditor(project, file) as TextEditor)

    override fun getEditorTypeId(): String = "SensitiveFileEditor"

    override fun getPolicy(): FileEditorPolicy = FileEditorPolicy.HIDE_DEFAULT_EDITOR
}

/** The IDE's regular text editor behind a hidden-content card; reveals after confirmation. */
class ProtectedTextEditor(
    private val project: Project,
    private val file: VirtualFile,
    private val delegate: TextEditor,
) : TextEditor by delegate {
    private val cards = CardLayout()
    private val root = JPanel(cards)
    private val hiddenPanel = HiddenContentPanel(file.name) { requestReveal() }
    private var revealed = false
    private var everRevealed = false
    private var prompting = false

    @Volatile
    private var disposed = false

    init {
        delegate.editor.putUserData(SecretMasker.PROTECTED_EDITOR, true)
        SecretMasker.getInstance().refreshNow(delegate.editor)
        root.add(hiddenPanel, HIDDEN)
        root.add(delegate.component, SHOWN)
        cards.show(root, HIDDEN)
    }

    override fun getComponent(): JComponent = root

    override fun getPreferredFocusedComponent(): JComponent? =
        if (revealed) delegate.preferredFocusedComponent else hiddenPanel

    override fun getName(): String = "SecretKeeper"

    override fun getFile(): VirtualFile = file

    // Structure View would list the file's keys while it is hidden.
    override fun getStructureViewBuilder(): StructureViewBuilder? = null

    override fun selectNotify() {
        delegate.selectNotify()
        if (!revealed) requestReveal()
    }

    override fun dispose() {
        disposed = true
        Disposer.dispose(delegate)
    }

    fun hide() {
        if (!revealed) return
        revealed = false
        cards.show(root, HIDDEN)
    }

    private fun reveal() {
        revealed = true
        everRevealed = true
        cards.show(root, SHOWN)
        IdeFocusManager.getInstance(project).requestFocus(delegate.editor.contentComponent, true)
    }

    private fun requestReveal() {
        if (prompting) return
        prompting = true
        ApplicationManager.getApplication().invokeLater({
            prompting = false
            if (revealed) return@invokeLater
            val dialog = FileWarningDialog(project, file, closeOnCancel = !everRevealed)
            if (dialog.showAndGet()) {
                if (dialog.trustRequested) SecretKeeperProjectState.getInstance(project).trust(file)
                reveal()
            } else if (!everRevealed) {
                FileEditorManager.getInstance(project).closeFile(file)
            }
        }, ModalityState.NON_MODAL, Condition<Any?> { disposed || project.isDisposed })
    }

    private companion object {
        const val HIDDEN = "hidden"
        const val SHOWN = "shown"
    }
}

private class HiddenContentPanel(fileName: String, onReveal: () -> Unit) : JBPanelWithEmptyText() {
    init {
        isFocusable = true
        emptyText.text = "$fileName is hidden by SecretKeeper"
        emptyText.appendLine("Show contents…", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { onReveal() }
    }
}
