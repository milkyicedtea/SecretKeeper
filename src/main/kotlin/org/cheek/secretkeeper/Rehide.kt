package org.cheek.secretkeeper

import com.intellij.ide.ui.UISettings
import com.intellij.ide.ui.UISettingsListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationActivationListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.wm.IdeFrame
import com.intellij.util.concurrency.AppExecutorUtil
import java.awt.AWTEvent
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class RehideOnFocusLoss : ApplicationActivationListener {
    override fun applicationDeactivated(ideFrame: IdeFrame) {
        if (SecretKeeperSettings.getInstance().state.rehideOnFocusLoss) hideEverywhere()
    }
}

class RehideOnTabSwitch : FileEditorManagerListener {
    override fun selectionChanged(event: FileEditorManagerEvent) {
        if (!SecretKeeperSettings.getInstance().state.rehideOnTabSwitch) return
        val old = event.oldEditor
        if (old is ProtectedTextEditor) old.hide() else if (old is TextEditor) SecretMasker.getInstance().collapse(old.editor)
    }
}

class PresentationModeListener : UISettingsListener {
    override fun uiSettingsChanged(uiSettings: UISettings) = ProtectionController.getInstance().uiSettingsChanged()
}

@Service(Service.Level.APP)
class IdleRehideWatcher : Disposable {
    @Volatile
    private var lastActivity = System.currentTimeMillis()

    @Volatile
    private var hiddenSinceActivity = false

    private val activityListener = AWTEventListener {
        lastActivity = System.currentTimeMillis()
        hiddenSinceActivity = false
    }

    private val task: ScheduledFuture<*>

    init {
        val mask = AWTEvent.KEY_EVENT_MASK or AWTEvent.MOUSE_EVENT_MASK or
            AWTEvent.MOUSE_MOTION_EVENT_MASK or AWTEvent.MOUSE_WHEEL_EVENT_MASK
        Toolkit.getDefaultToolkit().addAWTEventListener(activityListener, mask)
        task = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(::checkIdle, 15, 15, TimeUnit.SECONDS)
    }

    private fun checkIdle() {
        val minutes = SecretKeeperSettings.getInstance().state.rehideIdleMinute
        if (minutes <= 0 || hiddenSinceActivity) return
        if (System.currentTimeMillis() - lastActivity < minutes * 60_000L) return
        hiddenSinceActivity = true
        ApplicationManager.getApplication().invokeLater { hideEverywhere() }
    }

    override fun dispose() {
        task.cancel(false)
        Toolkit.getDefaultToolkit().removeAWTEventListener(activityListener)
    }
}
