package org.cheek.secretkeeper

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile

enum class ProtectionMode { BLUR, MASK }

@Service(Service.Level.APP)
@State(name = "SecretKeeperSettings", storages = [Storage("secretkeeper.xml")])
class SecretKeeperSettings : PersistentStateComponent<SecretKeeperSettings.State> {
    class State {
        var mode = ProtectionMode.BLUR
        var blurInPresentationMode = true
        var filePatterns = SensitiveFileDefaults.PATTERNS
        var allowPatterns = SensitiveFileDefaults.ALLOW
        var contextScanEnabled = true
        var maskDetectedSecrets = true
        var entropyEnabled = true
        var entropyThreshold = 4.3
        var entropyMinLength = 24
        var customRules = ""
        var useGitLeaksConfig = true
        var commitCheckEnabled = true
        var gitignoreAuditEnabled = true
        var warnOnCopy = true
        var rehideOnFocusLoss = false
        var rehideOnTabSwitch = false
        var rehideIdleMinute = 0
    }

    private var state = State()

    @Volatile
    var version = 0L
        private set

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
        version++
    }

    fun changed() {
        version ++
        ProtectionController.getInstance().settingsChanged()
    }

    companion object {
        fun getInstance(): SecretKeeperSettings = service()
    }
}

@Service(Service.Level.PROJECT)
@State(name = "SecretKeeperProject", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class SecretKeeperProjectState : PersistentStateComponent<SecretKeeperProjectState.State> {
    class State {
        var trustedFiles: List<String> = emptyList()
        var gitignoreAuditDismissed = false
    }

    private var state = State()

    override fun getState(): State = state

    override fun loadState(state: State) {
        this.state = state
    }

    fun isTrusted(file: VirtualFile): Boolean = file.url in state.trustedFiles

    fun trust(file: VirtualFile) {
        if (!isTrusted(file)) state.trustedFiles += file.url
    }

    fun forgetTrustedFiles() {
        state.trustedFiles = emptyList()
    }

    companion object {
        fun getInstance(project: Project): SecretKeeperProjectState = project.service()
    }
}