package org.cheek.secretkeeper

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import java.io.IOException

@Service(Service.Level.PROJECT)
class SensitiveFileMatcher(private val project: Project) {
    private class Compiled(val settingsVersion: Long, val dotFileStamp: Long, val include: GlobSet, val exclude: GlobSet)

    @Volatile
    private var compiled: Compiled? = null

    fun isSensitive(file: VirtualFile): Boolean =
        !file.isDirectory && matches(file.name, if (file.isInLocalFileSystem) file.path else null)

    fun isSensitive(path: FilePath): Boolean = !path.isDirectory && matches(path.name, path.path)

    private fun matches(name: String, absolutePath: String?): Boolean {
        val patterns = compiled()
        val relativePath = absolutePath?.let(::relativize)
        return patterns.include.matches(name, relativePath) && !patterns.exclude.matches(name, relativePath)
    }

    private fun relativize(path: String): String? {
        val base = project.basePath ?: return null
        return FileUtil.getRelativePath(base, path, '/')?.takeUnless { it.startsWith("..") }
    }

    private fun compiled(): Compiled {
        val settings = SecretKeeperSettings.getInstance()
        val dotFile = findProjectFile(project, DOT_FILE)
        val stamp = dotFile?.modificationStamp ?: -1L
        compiled?.let { if (it.settingsVersion == settings.version && it.dotFileStamp == stamp) return it }

        val (include, exclude) = GlobSet.split(settings.state.filePatterns)
        val allow = GlobSet.split(settings.state.allowPatterns).let { (a, b) -> a + b }
        val (projectInclude, projectExclude) = dotFile?.let { GlobSet.split(loadText(it)) }
            ?: Pair(emptyList<String>(), emptyList<String>())
        val ignoreCase = !SystemInfo.isFileSystemCaseSensitive
        return Compiled(
            settings.version,
            stamp,
            GlobSet.of(include + projectInclude, ignoreCase),
            GlobSet.of(exclude + allow + projectExclude, ignoreCase),
        ).also { compiled = it }
    }

    companion object {
        const val DOT_FILE = ".secretkeeper"

        fun getInstance(project: Project): SensitiveFileMatcher = project.service()
    }
}

/** Sensitive, and not marked "don't ask again" in this project. */
fun Project.isProtectedFile(file: VirtualFile): Boolean =
    SensitiveFileMatcher.getInstance(this).isSensitive(file) && !SecretKeeperProjectState.getInstance(this).isTrusted(file)

internal fun findProjectFile(project: Project, name: String): VirtualFile? =
    project.basePath?.let { LocalFileSystem.getInstance().findFileByPath("$it/$name") }

internal fun loadText(file: VirtualFile): String =
    try {
        VfsUtilCore.loadText(file)
    } catch (e: IOException) {
        ""
    }
