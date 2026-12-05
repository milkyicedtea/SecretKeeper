package org.cheek.secretkeeper

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.wm.WindowManager

@Service(Service.Level.APP)
class ProtectionController {
    private var lastMode = effectiveMode()
    private var lastPatterns = patternsKey()
    private var lastPresenting = UISettings.getInstance().presentationMode

    /** The configured mode, or Blur while Presentation Mode forces it. */
    fun effectiveMode(): ProtectionMode =
        if (isBlurForcedByPresentationMode()) ProtectionMode.BLUR else SecretKeeperSettings.getInstance().state.mode

    fun isBlurForcedByPresentationMode(): Boolean {
        val state = SecretKeeperSettings.getInstance().state
        return state.blurInPresentationMode && state.mode != ProtectionMode.BLUR && UISettings.getInstance().presentationMode
    }

    fun settingsChanged() {
        syncOpenEditors()
        SecretMasker.getInstance().refreshAll()
        for (project in openProjects()) {
            DaemonCodeAnalyzer.getInstance(project).restart()
            updateWidget(project)
        }
    }

    fun uiSettingsChanged() {
        val presenting = UISettings.getInstance().presentationMode
        if (presenting == lastPresenting) return
        lastPresenting = presenting
        if (presenting) hideEverywhere()
        syncOpenEditors()
        openProjects().forEach(::updateWidget)
    }

    /** Reopens sensitive files (and files still shown protected) so they get the current editor kind. */
    fun reprotect(project: Project) {
        val manager = FileEditorManager.getInstance(project)
        val matcher = SensitiveFileMatcher.getInstance(project)
        val selected = manager.selectedFiles.toSet()
        for (file in manager.openFiles) {
            val protectedNow = manager.getAllEditors(file).any { it is ProtectedTextEditor }
            if (!protectedNow && !matcher.isSensitive(file)) continue
            manager.closeFile(file)
            manager.openFile(file, file in selected)
        }
    }

    private fun syncOpenEditors() {
        val mode = effectiveMode()
        val patterns = patternsKey()
        if (mode == lastMode && patterns == lastPatterns) return
        lastMode = mode
        lastPatterns = patterns
        openProjects().forEach(::reprotect)
    }

    private fun patternsKey(): String {
        val state = SecretKeeperSettings.getInstance().state
        return state.filePatterns + '\u0000' + state.allowPatterns
    }

    private fun openProjects(): List<Project> = ProjectManager.getInstance().openProjects.filterNot { it.isDisposed }

    private fun updateWidget(project: Project) {
        WindowManager.getInstance().getStatusBar(project)?.updateWidget(ProtectionWidgetFactory.ID)
    }

    companion object {
        fun getInstance(): ProtectionController = service()
    }
}

/** Blurs every protected editor and re-masks every revealed value. */
fun hideAll(project: Project) {
    for (editor in FileEditorManager.getInstance(project).allEditors) if (editor is ProtectedTextEditor) editor.hide()
    SecretMasker.getInstance().collapseAll()
}

fun hideEverywhere() {
    ProjectManager.getInstance().openProjects.forEach(::hideAll)
}

class SecretKeeperStartupActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
        service<ProtectionController>()
        service<IdleRehideWatcher>()
        val auditEnabled = SecretKeeperSettings.getInstance().state.gitignoreAuditEnabled
        if (auditEnabled && !SecretKeeperProjectState.getInstance(project).state.gitignoreAuditDismissed) {
            GitignoreAudit.run(project, reportClean = false)
        }
    }
}
