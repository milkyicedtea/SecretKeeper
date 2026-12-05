package org.cheek.secretkeeper

import com.intellij.diff.DiffContext
import com.intellij.diff.DiffExtension
import com.intellij.diff.FrameDiffTool
import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.requests.ContentDiffRequest
import com.intellij.diff.requests.DiffRequest
import com.intellij.diff.tools.fragmented.UnifiedDiffViewer
import com.intellij.openapi.editor.EditorFactory

/** Masks both sides of diffs of sensitive files (commit preview, Local History, VCS log) in either mode. */
class SensitiveDiffExtension : DiffExtension() {
    override fun onViewerCreated(viewer: FrameDiffTool.DiffViewer, context: DiffContext, request: DiffRequest) {
        val project = context.project ?: return
        val contents = (request as? ContentDiffRequest)?.contents?.filterIsInstance<DocumentContent>() ?: return
        val matcher = SensitiveFileMatcher.getInstance(project)
        if (contents.none { content -> content.highlightFile?.let(matcher::isSensitive) == true }) return

        val documents = contents.map { it.document }.toMutableList()
        if (viewer is UnifiedDiffViewer) documents += viewer.editor.document
        val masker = SecretMasker.getInstance()
        for (document in documents) {
            document.putUserData(SecretMasker.SENSITIVE_DOCUMENT, true)
            EditorFactory.getInstance().getEditors(document).forEach(masker::refreshNow)
        }
    }
}
