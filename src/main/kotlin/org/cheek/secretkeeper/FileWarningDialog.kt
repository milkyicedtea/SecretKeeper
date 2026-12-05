package org.cheek.secretkeeper

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.DoNotAskOption as PlatformDoNotAskOption
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.dsl.builder.panel
import javax.swing.JComponent

class FileWarningDialog(project: Project, private val file: VirtualFile, closeOnCancel: Boolean) : DialogWrapper(project) {
    var trustRequested = false
        private set

    init {
        title = "Sensitive File"
        setOKButtonText("Show Contents")
        setCancelButtonText(if (closeOnCancel) "Close File" else "Keep Hidden")
        setDoNotAskOption(object : PlatformDoNotAskOption.Adapter() {
            override fun rememberChoice(isSelected: Boolean, exitCode: Int) {
                trustRequested = isSelected && exitCode == OK_EXIT_CODE
            }

            override fun getDoNotShowMessage(): String = "Don't ask again for this file in this project"
        })
        init()
    }

    override fun createCenterPanel(): JComponent = panel {
        row { label("'${file.name}' may contain secrets.") }
        row { label("If you are sharing your screen, keep it hidden.") }
    }
}
