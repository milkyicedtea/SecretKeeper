package org.cheek.secretkeeper

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.DumbAwareToggleAction

abstract class ProjectAction : DumbAwareAction() {
    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}

class HideAllSecretsAction : ProjectAction() {
    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let(::hideAll)
    }
}

class CheckGitignoreAction : ProjectAction() {
    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let { GitignoreAudit.run(it, reportClean = true) }
    }
}

class OpenSecretKeeperSettingsAction : DumbAwareAction() {
    override fun actionPerformed(e: AnActionEvent) {
        ShowSettingsUtil.getInstance().showSettingsDialog(e.project, SecretKeeperConfigurable::class.java)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}

abstract class SetProtectionModeAction(private val mode: ProtectionMode) : DumbAwareToggleAction() {
    override fun isSelected(e: AnActionEvent): Boolean = SecretKeeperSettings.getInstance().state.mode == mode

    override fun setSelected(e: AnActionEvent, state: Boolean) {
        if (!state) return
        val settings = SecretKeeperSettings.getInstance()
        settings.state.mode = mode
        settings.changed()
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}

class UseBlurModeAction : SetProtectionModeAction(ProtectionMode.BLUR)

class UseMaskModeAction : SetProtectionModeAction(ProtectionMode.MASK)
