package org.cheek.secretkeeper

import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile

class HardcodedSecretInspection : LocalInspectionTool() {
    override fun runForWholeFile(): Boolean = true

    override fun checkFile(file: PsiFile, manager: InspectionManager, isOnTheFly: Boolean): Array<ProblemDescriptor>? {
        if (!SecretKeeperSettings.getInstance().state.contextScanEnabled) return null
        val viewProvider = file.viewProvider
        if (file !== viewProvider.getPsi(viewProvider.baseLanguage)) return null
        val matches = SecretScanner.getInstance(file.project).scan(viewProvider.contents)
        if (matches.isEmpty()) return null
        return matches.map {
            manager.createProblemDescriptor(
                file,
                TextRange(it.start, it.end),
                "Possible hardcoded secret (${it.ruleId})",
                ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
                isOnTheFly,
            )
        }.toTypedArray()
    }
}
