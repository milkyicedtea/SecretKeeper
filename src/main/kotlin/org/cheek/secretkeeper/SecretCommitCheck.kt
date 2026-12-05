package org.cheek.secretkeeper

import com.intellij.notification.NotificationType
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.highlighter.EditorHighlighterFactory
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ThrowableComputable
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.CheckinProjectPanel
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.changes.BinaryContentRevision
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vcs.changes.CommitContext
import com.intellij.openapi.vcs.changes.ContentRevision
import com.intellij.openapi.vcs.changes.ui.BooleanCommitOption
import com.intellij.openapi.vcs.checkin.CheckinHandler
import com.intellij.openapi.vcs.checkin.CheckinHandlerFactory
import com.intellij.openapi.vcs.checkin.CommitCheck
import com.intellij.openapi.vcs.checkin.CommitInfo
import com.intellij.openapi.vcs.checkin.CommitProblem
import com.intellij.openapi.vcs.checkin.CommitProblemWithDetails
import com.intellij.openapi.vcs.ui.RefreshableOnComponent
import com.intellij.ui.JBSplitter
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import com.intellij.vcs.commit.AbstractCommitWorkflow
import com.intellij.vcs.commit.AbstractCommitWorkflowHandler
import com.intellij.vcs.commit.ChangesViewCommitWorkflowUi
import com.intellij.vcs.commit.CommitWorkflowListener
import com.intellij.vcs.commit.CommitWorkflowUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.event.ActionEvent
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel

class SecretCommitCheckFactory : CheckinHandlerFactory() {
    override fun createHandler(panel: CheckinProjectPanel, commitContext: CommitContext): CheckinHandler = SecretCommitCheck(panel)
}

class SecretCommitCheck(private val panel: CheckinProjectPanel) : CheckinHandler(), CommitCheck {
    private val stagingTracker = CommitStagingTracker.of(panel)

    override fun getExecutionOrder(): CommitCheck.ExecutionOrder = CommitCheck.ExecutionOrder.EARLY

    override fun isDumbAware(): Boolean = true

    override fun isEnabled(): Boolean = SecretKeeperSettings.getInstance().state.commitCheckEnabled

    override fun getBeforeCheckinConfigurationPanel(): RefreshableOnComponent =
        BooleanCommitOption(panel, "Check for secrets (SecretKeeper)", false, SecretKeeperSettings.getInstance().state::commitCheckEnabled)

    // A single tail call keeps this free of a coroutine state machine, whose spilled-variable cleanup
    // (kotlin.coroutines.jvm.internal.SpillingKt) is missing from the stdlib bundled with 2023.x IDEs.
    override suspend fun runCheck(commitInfo: CommitInfo): CommitProblem? = withContext(Dispatchers.IO) {
        val project = panel.project
        val findings = findSecrets(project, commitInfo.committedChanges, coroutineContext.job)
        if (findings.isEmpty()) return@withContext null
        // Stopping the commit must leave the index as it was: unstage what the IDE staged for this commit.
        val staged = stagingTracker?.stagedForCommit.orEmpty()
        GitignoreSupport.runGit(project, listOf("rm", "-r", "--cached", "--quiet", "--ignore-unmatch"), staged).forEach { error ->
            notificationGroup().createNotification("Could not unstage files after stopping the commit: $error", NotificationType.ERROR).notify(project)
        }
        stagingTracker?.restoreInclusion(project, staged)
        SecretsCommitProblem(findings, staged)
    }
}

/**
 * Records the unversioned files ticked in the commit UI when a commit starts. The IDE `git add`s them before any
 * commit check runs, and by then they are no longer unversioned, so this is the only record of what it staged.
 * One tracker per commit workflow: commit handlers are recreated after every commit, the workflow is not.
 */
private class CommitStagingTracker private constructor(ui: CommitWorkflowUi) : CommitWorkflowListener {
    private val uiRef = WeakReference(ui)

    @Volatile
    var stagedForCommit: List<FilePath> = emptyList()
        private set

    // Fired on the EDT before the commit session runs, so before the IDE stages anything.
    override fun executionStarted() {
        stagedForCommit = uiRef.get()?.getIncludedUnversionedFiles().orEmpty()
    }

    /**
     * Unstaged files show up as unversioned again but unticked; tick them again in the commit tool window once the
     * change list has refreshed, so stopping the commit leaves the selection as it was.
     */
    fun restoreInclusion(project: Project, paths: List<FilePath>) {
        if (paths.isEmpty()) return
        ChangeListManager.getInstance(project).invokeAfterUpdate(false) {
            (uiRef.get() as? ChangesViewCommitWorkflowUi)?.inclusionModel?.addInclusion(paths)
        }
    }

    companion object {
        private val trackers = WeakHashMap<AbstractCommitWorkflow, CommitStagingTracker>()

        fun of(panel: CheckinProjectPanel): CommitStagingTracker? {
            val handler = panel.commitWorkflowHandler as? AbstractCommitWorkflowHandler<*, *> ?: return null
            val workflow = handler.workflow
            val ui = handler.ui
            synchronized(trackers) {
                return trackers.getOrPut(workflow) { CommitStagingTracker(ui).also { workflow.addListener(it, ui) } }
            }
        }
    }
}

/** A file in the commit, with the content being committed (null for binary or unreadable revisions). */
internal class CommittedFile(val path: FilePath, val content: String?, val isSensitive: Boolean)

internal class SecretFinding(val file: CommittedFile, val rule: String, val line: Int?)

private fun findSecrets(project: Project, changes: List<Change>, job: Job): List<SecretFinding> {
    val matcher = SensitiveFileMatcher.getInstance(project)
    val scanner = SecretScanner.getInstance(project)
    val scanContent = SecretKeeperSettings.getInstance().state.contextScanEnabled
    val findings = ArrayList<SecretFinding>()
    for (change in changes) {
        job.ensureActive()
        val after = change.afterRevision ?: continue // deleting a secret file is fine
        val path = after.file
        val sensitive = matcher.isSensitive(path)
        val binary = after is BinaryContentRevision || path.fileType.isBinary
        val afterText = if (!binary && (sensitive || scanContent)) contentOf(after) else null
        val file = CommittedFile(path, afterText, sensitive)
        if (sensitive) findings += SecretFinding(file, "sensitive file", null)
        if (!scanContent || afterText == null) continue
        // Secrets already present in the previous revision are not new to this commit.
        val known = change.beforeRevision?.let(::contentOf)
            ?.let { before -> scanner.scan(before).mapTo(HashSet()) { before.substring(it.start, it.end) } }
            .orEmpty()
        for (match in scanner.scan(afterText)) {
            if (afterText.substring(match.start, match.end) in known) continue
            findings += SecretFinding(file, match.ruleId, StringUtil.offsetToLineNumber(afterText, match.start) + 1)
        }
    }
    return findings
}

private fun contentOf(revision: ContentRevision): String? =
    try {
        revision.content
    } catch (e: VcsException) {
        null
    }

/** [staged]: files the IDE staged for this commit and the check unstaged again. */
private class SecretsCommitProblem(private val findings: List<SecretFinding>, private val staged: List<FilePath>) : CommitProblemWithDetails {
    override val text: String
        get() {
            val files = findings.map { it.file.path.name }.distinct()
            val more = if (files.size > 3) ", …" else ""
            return "Possible secrets in ${files.size} file(s): ${files.take(3).joinToString()}$more"
        }

    override val showDetailsAction: String get() = "Review…"

    /** Commit tool window: the commit is already stopped, and the IDE offers its own "Commit Anyway". */
    override fun showDetails(project: Project) {
        SecretReviewDialog(project, findings, decidesCommit = false).show()
    }

    /** Commit dialog: the review decides. Only an explicit "Commit Anyway" commits; closing the review cancels. */
    override fun showModalSolution(project: Project, commitInfo: CommitInfo): CheckinHandler.ReturnResult {
        if (!SecretReviewDialog(project, findings, decidesCommit = true).showAndGet()) return CheckinHandler.ReturnResult.CANCEL
        if (staged.isEmpty()) return CheckinHandler.ReturnResult.COMMIT
        // Committing after all: restage what runCheck unstaged, or the commit would miss those files.
        val errors = ProgressManager.getInstance().runProcessWithProgressSynchronously(
            ThrowableComputable<List<String>, RuntimeException> { GitignoreSupport.runGit(project, listOf("add"), staged) },
            "Staging files for commit",
            false,
            project,
        )
        if (errors.isEmpty()) return CheckinHandler.ReturnResult.COMMIT
        notificationGroup().createNotification("Commit cancelled: ${errors.joinToString("; ")}", NotificationType.ERROR).notify(project)
        return CheckinHandler.ReturnResult.CANCEL
    }
}

private class SecretReviewDialog(
    private val project: Project,
    private val findings: List<SecretFinding>,
    private val decidesCommit: Boolean,
) : DialogWrapper(project) {
    private val ignorable = findings.filter { it.file.isSensitive }.map { it.file.path }.distinct()
    private val viewers = HashMap<CommittedFile, Editor>()
    private val contentHolder = JPanel(BorderLayout())

    private val addToGitignoreAction = object : DialogWrapperAction("Add Sensitive Files to .gitignore") {
        override fun doAction(e: ActionEvent) {
            GitignoreSupport.addToGitignore(project, ignorable)
            close(CANCEL_EXIT_CODE)
        }
    }

    init {
        title = "Possible Secrets in Commit"
        addToGitignoreAction.isEnabled = ignorable.isNotEmpty()
        if (decidesCommit) {
            setOKButtonText("Commit Anyway")
            setCancelButtonText("Cancel Commit")
            // Enter and Escape both cancel; committing takes a deliberate click.
            okAction.putValue(DEFAULT_ACTION, null)
            cancelAction.putValue(DEFAULT_ACTION, true)
        } else {
            setOKButtonText("Close")
        }
        Disposer.register(disposable) { viewers.values.forEach(EditorFactory.getInstance()::releaseEditor) }
        init()
    }

    override fun createCenterPanel(): JComponent {
        val list = JBList(findings)
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.cellRenderer = SimpleListCellRenderer.create("") { it.presentableText(project) }
        list.addListSelectionListener { if (!it.valueIsAdjusting) list.selectedValue?.let(::show) }

        val splitter = JBSplitter(false, 0.35f)
        splitter.firstComponent = JBScrollPane(list)
        splitter.secondComponent = contentHolder
        splitter.preferredSize = JBUI.size(900, 500)
        list.selectedIndex = 0

        val hint = if (decidesCommit) {
            "Shows the content being committed; click •••••• to reveal a value. " +
                "To leave a file out, cancel and uncheck it in the commit tree."
        } else {
            "Shows the content being committed; click •••••• to reveal a value. " +
                "To leave a file out, uncheck it in the commit tree."
        }
        return panel {
            row { comment(hint) }
            row { cell(splitter).align(Align.FILL) }.resizableRow()
        }
    }

    override fun getPreferredFocusedComponent(): JComponent? = null

    override fun getDimensionServiceKey(): String = "SecretKeeper.SecretReview"

    override fun createActions(): Array<Action> =
        if (decidesCommit) arrayOf(addToGitignoreAction, okAction, cancelAction) else arrayOf(addToGitignoreAction, okAction)

    private fun show(finding: SecretFinding) {
        val component = viewer(finding.file)?.also { editor ->
            // Every selection starts hidden again, even another entry in the same file.
            SecretMasker.getInstance().collapse(editor)
            finding.line?.let { line ->
                editor.caretModel.moveToLogicalPosition(LogicalPosition(line - 1, 0))
                editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
            }
        }?.component ?: JBPanelWithEmptyText().withEmptyText("Content not available (binary or unreadable file)")
        contentHolder.removeAll()
        contentHolder.add(component, BorderLayout.CENTER)
        contentHolder.revalidate()
        contentHolder.repaint()
    }

    private fun viewer(file: CommittedFile): Editor? {
        if (file.content == null) return null
        return viewers.getOrPut(file) { createCommittedContentViewer(project, file) }
    }
}

/** Read-only, masked view of the committed content. Masks are applied by [SecretMasker] as the editor is created. */
internal fun createCommittedContentViewer(project: Project, file: CommittedFile): Editor {
    val factory = EditorFactory.getInstance()
    val document = factory.createDocument(StringUtil.convertLineSeparators(file.content.orEmpty()))
    if (file.isSensitive) document.putUserData(SecretMasker.SENSITIVE_DOCUMENT, true)
    val editor = factory.createViewer(document, project) as EditorEx
    editor.highlighter = EditorHighlighterFactory.getInstance().createEditorHighlighter(project, file.path.fileType)
    editor.settings.isLineNumbersShown = true
    editor.settings.isCaretRowShown = true
    return editor
}

private fun SecretFinding.presentableText(project: Project): String {
    val path = file.path.path
    val location = project.basePath?.let { FileUtil.getRelativePath(it, path, '/') } ?: path
    return if (line == null) "$location — $rule" else "$location:$line — $rule"
}
