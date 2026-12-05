package org.cheek.secretkeeper

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project

@Service(Service.Level.PROJECT)
class SecretScanner(private val project: Project) {
    private class Compiled(val settingsVersion: Long, val gitleaksStamp: Long, val rules: List<SecretRule>)

    @Volatile
    private var compiled: Compiled? = null

    fun scan(text: CharSequence): List<SecretMatch> {
        if (text.length > MAX_SCAN_LENGTH) return emptyList()
        val state = SecretKeeperSettings.getInstance().state
        val entropy = if (state.entropyEnabled) EntropyOptions(state.entropyThreshold, state.entropyMinLength) else null
        return SecretDetection.scan(text, rules(), entropy)
    }

    /** Status line for the settings page, or null when the project has no gitleaks config. */
    fun gitleaksSummary(): String? {
        val file = findProjectFile(project, GITLEAKS_FILE) ?: return null
        val parsed = SecretDetection.parseGitleaksConfig(loadText(file))
        val skipped = if (parsed.errors.isEmpty()) "" else ", ${parsed.errors.size} skipped (unsupported regex)"
        return "$GITLEAKS_FILE: ${parsed.rules.size} rules loaded$skipped"
    }

    private fun rules(): List<SecretRule> {
        val settings = SecretKeeperSettings.getInstance()
        val gitleaksFile = if (settings.state.useGitLeaksConfig) findProjectFile(project, GITLEAKS_FILE) else null
        val stamp = gitleaksFile?.modificationStamp ?: -1L
        compiled?.let { if (it.settingsVersion == settings.version && it.gitleaksStamp == stamp) return it.rules }

        val custom = SecretDetection.parseCustomRules(settings.state.customRules).rules
        val gitleaks = gitleaksFile?.let { SecretDetection.parseGitleaksConfig(loadText(it)) }
        gitleaks?.errors?.takeIf { it.isNotEmpty() }?.let { LOG.warn("Skipped rules from $GITLEAKS_FILE: $it") }
        val rules = SecretDetection.BUILT_IN_RULES + custom + gitleaks?.rules.orEmpty()
        compiled = Compiled(settings.version, stamp, rules)
        return rules
    }

    companion object {
        const val GITLEAKS_FILE = ".gitleaks.toml"
        const val MAX_SCAN_LENGTH = 1_000_000
        private val LOG = logger<SecretScanner>()

        fun getInstance(project: Project): SecretScanner = project.service()
    }
}
