package org.cheek.secretkeeper

import com.intellij.openapi.editor.EditorFactory
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.vcsUtil.VcsUtil

class ReviewViewerTest : BasePlatformTestCase() {
    private fun folds(name: String, text: String, sensitive: Boolean): List<String> {
        val path = VcsUtil.getFilePath("/tmp/x/$name", false)
        val editor = createCommittedContentViewer(project, CommittedFile(path, text, sensitive))
        try {
            return editor.foldingModel.allFoldRegions.map { "${editor.document.text.substring(it.startOffset, it.endOffset)}:${it.isExpanded}" }
        } finally {
            EditorFactory.getInstance().releaseEditor(editor)
        }
    }

    fun testSensitiveFileMasksEveryValue() {
        assertEquals(
            listOf("hunter2:false", "Zq8vR2mXk9TfL3wYp7HsN4cJb6GdE1uAo5KiW0eQ:false"),
            folds(".env", "DB_PASSWORD=hunter2\r\nAPI_KEY=Zq8vR2mXk9TfL3wYp7HsN4cJb6GdE1uAo5KiW0eQ\r\n", true),
        )
    }

    fun testOtherFileMasksDetectedSecrets() {
        assertEquals(listOf("AKIAZ7Q4N2XK8V5LJ3MP:false"), folds("config.txt", "aws = \"AKIAZ7Q4N2XK8V5LJ3MP\"\n", false))
    }
}
