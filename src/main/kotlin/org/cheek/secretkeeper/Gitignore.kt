package org.cheek.secretkeeper

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.util.ExecUtil
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroup
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.vcsUtil.VcsUtil
import java.io.IOException
import java.util.concurrent.Callable

internal fun notificationGroup(): NotificationGroup =
    NotificationGroupManager.getInstance().getNotificationGroup("SecretKeeper")

object GitignoreSupport {
    /** Appends `/relative/path` entries to each Git root's .gitignore. EDT only. */
    fun addToGitignore(project: Project, paths: Collection<FilePath>) {
        val byRoot = groupByGitRoot(project, paths)
        if (byRoot.isEmpty()) return
        WriteCommandAction.runWriteCommandAction(project, "Add to .gitignore", null, Runnable {
            for ((root, rootPaths) in byRoot) {
                try {
                    appendEntries(root, rootPaths)
                } catch (e: IOException) {
                    notificationGroup()
                        .createNotification("Could not update .gitignore in ${root.path}: ${e.message}", NotificationType.ERROR)
                        .notify(project)
                }
            }
        })
        VcsDirtyScopeManager.getInstance(project).markEverythingDirty()
    }

    /** `git rm --cached`: keeps the files on disk, removes them from the index. */
    fun stopTracking(project: Project, paths: Collection<FilePath>) {
        object : Task.Backgroundable(project, "Removing sensitive files from the Git index") {
            override fun run(indicator: ProgressIndicator) {
                runGit(project, listOf("rm", "--cached", "--quiet"), paths).forEach { error ->
                    notificationGroup().createNotification(error, NotificationType.ERROR).notify(project)
                }
            }
        }.queue()
    }

    /**
     * Runs `git <args> -- <paths>` once per Git root, blocking, then marks the paths dirty.
     * Returns one error message per root that failed.
     */
    fun runGit(project: Project, args: List<String>, paths: Collection<FilePath>): List<String> {
        val errors = ArrayList<String>()
        for ((root, rootPaths) in groupByGitRoot(project, paths)) {
            val relative = rootPaths.mapNotNull { FileUtil.getRelativePath(root.path, it.path, '/') }
            val command = GeneralCommandLine("git")
                .withParameters(args)
                .withParameters("--")
                .withParameters(relative)
                .withWorkDirectory(root.path)
            val name = "git ${args.joinToString(" ")}"
            try {
                val output = ExecUtil.execAndGetOutput(command)
                if (output.exitCode != 0) errors += "$name failed: ${output.stderr.trim()}"
            } catch (e: ExecutionException) {
                errors += "$name failed: ${e.message}"
            }
        }
        VcsDirtyScopeManager.getInstance(project).filePathsDirty(paths, null)
        return errors
    }

    private fun appendEntries(root: VirtualFile, paths: List<FilePath>) {
        val gitignore = root.findChild(".gitignore") ?: root.createChildData(this, ".gitignore")
        val document = FileDocumentManager.getInstance().getDocument(gitignore) ?: return
        val text = document.text
        val existing = text.lineSequence().map(String::trim).toHashSet()
        val entries = paths.mapNotNull { FileUtil.getRelativePath(root.path, it.path, '/') }
            .map { "/$it" }
            .distinct()
            .filterNot { it in existing }
        if (entries.isEmpty()) return
        val prefix = if (text.isEmpty() || text.endsWith("\n")) "" else "\n"
        document.insertString(document.textLength, entries.joinToString("\n", prefix = prefix, postfix = "\n"))
        FileDocumentManager.getInstance().saveDocument(document)
    }

    private fun groupByGitRoot(project: Project, paths: Collection<FilePath>): Map<VirtualFile, List<FilePath>> {
        val vcsManager = ProjectLevelVcsManager.getInstance(project)
        val result = LinkedHashMap<VirtualFile, MutableList<FilePath>>()
        for (path in paths) {
            val root = vcsManager.getVcsRootObjectFor(path) ?: continue
            if (root.vcs?.name != "Git") continue
            result.getOrPut(root.path) { ArrayList() } += path
        }
        return result
    }
}

object GitignoreAudit {
    fun run(project: Project, reportClean: Boolean) {
        ChangeListManager.getInstance(project).invokeAfterUpdate(false) {
            if (project.isDisposed) return@invokeAfterUpdate
            val (unignored, tracked) = ReadAction.nonBlocking(Callable { collect(project) }).executeSynchronously()
            if (unignored.isNotEmpty()) notifyUnignored(project, unignored)
            if (tracked.isNotEmpty()) notifyTracked(project, tracked)
            if (reportClean && unignored.isEmpty() && tracked.isEmpty()) {
                notificationGroup().createNotification("No unignored sensitive files found", NotificationType.INFORMATION).notify(project)
            }
        }
    }

    private fun collect(project: Project): Pair<List<VirtualFile>, List<VirtualFile>> {
        if (project.isDisposed) return emptyList<VirtualFile>() to emptyList()
        val matcher = SensitiveFileMatcher.getInstance(project)
        val changes = ChangeListManager.getInstance(project)
        val vcsManager = ProjectLevelVcsManager.getInstance(project)
        val unignored = ArrayList<VirtualFile>()
        val tracked = ArrayList<VirtualFile>()
        ProjectFileIndex.getInstance(project).iterateContent { file ->
            ProgressManager.checkCanceled()
            if (matcher.isSensitive(file) && vcsManager.getVcsFor(file)?.name == "Git" && !changes.isIgnoredFile(file)) {
                if (changes.isUnversioned(file)) unignored += file else tracked += file
            }
            true
        }
        return unignored to tracked
    }

    private fun notifyUnignored(project: Project, files: List<VirtualFile>) {
        notificationGroup()
            .createNotification(
                "Sensitive files are not in .gitignore",
                fileList(project, files) + "<br>They could be committed by accident.",
                NotificationType.WARNING,
            )
            .addAction(NotificationAction.createSimpleExpiring("Add to .gitignore") {
                GitignoreSupport.addToGitignore(project, files.map(VcsUtil::getFilePath))
            })
            .addAction(dismissAction(project))
            .notify(project)
    }

    private fun notifyTracked(project: Project, files: List<VirtualFile>) {
        val body = fileList(project, files) + "<br>Untracking them does not remove them from history: rotate any secrets they contain."
        notificationGroup()
            .createNotification("Sensitive files are committed to Git", body, NotificationType.WARNING)
            .addAction(NotificationAction.createSimpleExpiring("Untrack and add to .gitignore") {
                val paths = files.map(VcsUtil::getFilePath)
                GitignoreSupport.stopTracking(project, paths)
                GitignoreSupport.addToGitignore(project, paths)
            })
            .addAction(dismissAction(project))
            .notify(project)
    }

    private fun dismissAction(project: Project) = NotificationAction.createSimpleExpiring("Don't check this project") {
        SecretKeeperProjectState.getInstance(project).state.gitignoreAuditDismissed = true
    }

    private fun fileList(project: Project, files: List<VirtualFile>): String {
        val base = project.basePath
        val shown = files.take(5).joinToString("<br>") { file ->
            StringUtil.escapeXmlEntities(base?.let { FileUtil.getRelativePath(it, file.path, '/') } ?: file.path)
        }
        return if (files.size > 5) "$shown<br>…and ${files.size - 5} more" else shown
    }
}
