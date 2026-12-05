package org.cheek.secretkeeper

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.editor.ex.FoldingModelEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.impl.text.AsyncEditorLoader
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.DocumentUtil
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.Callable

/**
 * Hides secret values behind collapsed fold regions. Code folding only removes regions it created
 * (those carrying its signature key), so these survive reparsing.
 */
@Service(Service.Level.APP)
class SecretMasker : Disposable {
    private class MaskState(val disposable: Disposable) {
        /** Secret ranges from the last computation, folded or not; the copy guard uses them. */
        @Volatile
        var ranges: List<TextRange> = emptyList()
        var applying = false
        var foldedCount = 0
    }

    fun attach(editor: Editor) {
        if (editor.isOneLineMode || editor.editorKind == EditorKind.CONSOLE || editor.getUserData(STATE) != null) return
        val state = MaskState(Disposer.newDisposable("SecretKeeper mask"))
        Disposer.register(this, state.disposable)
        editor.putUserData(STATE, state)
        editor.document.addDocumentListener(object : DocumentListener {
            override fun documentChanged(event: DocumentEvent) = scheduleRefresh(editor)
        }, state.disposable)
        // Something else (e.g. a folding reset) removed our regions: put them back.
        (editor.foldingModel as? FoldingModelEx)?.addListener(object : FoldingListener {
            override fun onFoldProcessingEnd() {
                if (!state.applying && maskRegions(editor).size < state.foldedCount) scheduleRefresh(editor)
            }
        }, state.disposable)
        if (editor.document.textLength <= SYNC_LIMIT) refreshNow(editor) else scheduleRefresh(editor)
    }

    fun detach(editor: Editor) {
        val state = editor.getUserData(STATE) ?: return
        editor.putUserData(STATE, null)
        Disposer.dispose(state.disposable)
    }

    fun refreshNow(editor: Editor) {
        if (!editor.isDisposed) apply(editor, computeRanges(editor))
    }

    fun refreshAll() {
        for (editor in EditorFactory.getInstance().allEditors) if (editor.getUserData(STATE) != null) scheduleRefresh(editor)
    }

    fun collapse(editor: Editor) {
        val expanded = maskRegions(editor).filter { it.isExpanded }
        if (expanded.isNotEmpty()) editor.foldingModel.runBatchFoldingOperation { expanded.forEach { it.isExpanded = false } }
    }

    fun collapseAll() {
        EditorFactory.getInstance().allEditors.forEach(::collapse)
    }

    /** True when a copy in [editor] would put a known secret on the clipboard. */
    fun copiesSecret(editor: Editor): Boolean {
        val ranges = editor.getUserData(STATE)?.ranges.orEmpty()
        if (ranges.isEmpty()) return false
        return editor.caretModel.allCarets.any { caret ->
            val copied = if (caret.hasSelection()) {
                TextRange(caret.selectionStart, caret.selectionEnd)
            } else {
                DocumentUtil.getLineTextRange(editor.document, caret.logicalPosition.line)
            }
            ranges.any { it.intersectsStrict(copied) }
        }
    }

    private fun scheduleRefresh(editor: Editor) {
        ReadAction.nonBlocking(Callable { computeRanges(editor) })
            .expireWhen { editor.isDisposed }
            .coalesceBy(editor, this)
            .finishOnUiThread(ModalityState.any()) { apply(editor, it) }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    private fun computeRanges(editor: Editor): List<TextRange> {
        val document = editor.document
        val project = editor.project ?: ProjectManager.getInstance().defaultProject
        val file = editor.virtualFile ?: FileDocumentManager.getInstance().getFile(document)
        if (file != null && SecretKeeperProjectState.getInstance(project).isTrusted(file)) return emptyList()
        val sensitive = document.getUserData(SENSITIVE_DOCUMENT) == true ||
            (file != null && SensitiveFileMatcher.getInstance(project).isSensitive(file))
        val settings = SecretKeeperSettings.getInstance().state
        val text = document.immutableCharSequence
        val ranges = ArrayList<TextRange>()
        if (sensitive) ValueRanges.find(text).mapTo(ranges) { TextRange(it.first, it.last + 1) }
        if (settings.contextScanEnabled && settings.maskDetectedSecrets) {
            SecretScanner.getInstance(project).scan(text).mapTo(ranges) { TextRange(it.start, it.end) }
        }
        return merge(ranges)
    }

    private fun apply(editor: Editor, ranges: List<TextRange>) {
        if (editor.isDisposed) return
        val state = editor.getUserData(STATE) ?: return
        state.ranges = ranges
        // The editor inside a ProtectedTextEditor is hidden by blur instead.
        val wanted = if (editor.getUserData(PROTECTED_EDITOR) == true) emptyList() else ranges
        val existing = maskRegions(editor)
        if (existing.map { TextRange(it.startOffset, it.endOffset) } == wanted) {
            state.foldedCount = existing.size
            return
        }
        val folding = editor.foldingModel
        val wantedSet = wanted.toHashSet()
        state.applying = true
        try {
            folding.runBatchFoldingOperation {
                val kept = HashSet<TextRange>()
                for (region in existing) {
                    val range = TextRange(region.startOffset, region.endOffset)
                    if (region.isValid && range in wantedSet) kept += range else folding.removeFoldRegion(region)
                }
                for (range in wanted) {
                    if (range in kept) continue
                    folding.addFoldRegion(range.startOffset, range.endOffset, PLACEHOLDER)?.apply {
                        putUserData(MASK_REGION, true)
                        isExpanded = false
                    }
                }
            }
        } finally {
            state.applying = false
            state.foldedCount = maskRegions(editor).size
        }
    }

    private fun maskRegions(editor: Editor): List<FoldRegion> =
        editor.foldingModel.allFoldRegions.filter { it.getUserData(MASK_REGION) == true }

    private fun merge(ranges: List<TextRange>): List<TextRange> {
        if (ranges.size < 2) return ranges
        val sorted = ranges.sortedBy { it.startOffset }
        val merged = ArrayList<TextRange>(sorted.size)
        var current = sorted[0]
        for (range in sorted.subList(1, sorted.size)) {
            if (range.startOffset <= current.endOffset) {
                current = TextRange(current.startOffset, maxOf(current.endOffset, range.endOffset))
            } else {
                merged += current
                current = range
            }
        }
        merged += current
        return merged
    }

    override fun dispose() = Unit

    companion object {
        /** Set on the editor wrapped by [ProtectedTextEditor]. */
        val PROTECTED_EDITOR: Key<Boolean> = Key.create("SecretKeeper.protectedEditor")

        /** Set by [SensitiveDiffExtension] on diff documents showing a sensitive file. */
        val SENSITIVE_DOCUMENT: Key<Boolean> = Key.create("SecretKeeper.sensitiveDocument")

        private val STATE = Key.create<MaskState>("SecretKeeper.maskState")
        private val MASK_REGION = Key.create<Boolean>("SecretKeeper.maskRegion")
        private const val PLACEHOLDER = "••••••"
        private const val SYNC_LIMIT = 200_000

        fun getInstance(): SecretMasker = service()
    }
}

class MaskEditorFactoryListener : EditorFactoryListener {
    override fun editorCreated(event: EditorFactoryEvent) = SecretMasker.getInstance().attach(event.editor)

    override fun editorReleased(event: EditorFactoryEvent) = SecretMasker.getInstance().detach(event.editor)
}

class MaskRestoredFoldsListener : FileEditorManagerListener {
    override fun fileOpened(source: FileEditorManager, file: VirtualFile){
        for (fileEditor in source.getAllEditors(file)) {
            val editor = (fileEditor as? TextEditor)?.editor ?: continue
            AsyncEditorLoader.performWhenLoaded(editor) {
                if (!editor.isDisposed) SecretMasker.getInstance().collapse(editor)
            }
        }
    }
}
