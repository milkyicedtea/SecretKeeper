package org.cheek.secretkeeper

import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.ui.awt.RelativePoint
import com.intellij.util.Consumer
import java.awt.Component
import java.awt.Point
import java.awt.event.MouseEvent

class ProtectionWidgetFactory : StatusBarWidgetFactory {
    override fun getId(): String = ID

    override fun getDisplayName(): String = "SecretKeeper"

    override fun isAvailable(project: Project): Boolean = true

    override fun createWidget(project: Project): StatusBarWidget = ProtectionWidget()

    override fun disposeWidget(widget: StatusBarWidget) = Disposer.dispose(widget)

    override fun canBeEnabledOn(statusBar: StatusBar): Boolean = true

    companion object {
        const val ID = "SecretKeeper.Protection"
    }
}

private class ProtectionWidget : StatusBarWidget, StatusBarWidget.TextPresentation {
    override fun ID(): String = ProtectionWidgetFactory.ID

    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this

    override fun getText(): String =
        if (ProtectionController.getInstance().effectiveMode() == ProtectionMode.BLUR) "Secrets: Blur" else "Secrets: Mask"

    override fun getAlignment(): Float = Component.CENTER_ALIGNMENT

    override fun getTooltipText(): String =
        if (ProtectionController.getInstance().isBlurForcedByPresentationMode()) {
            "SecretKeeper: Blur is forced in Presentation Mode"
        } else {
            "SecretKeeper protection mode. Click for options."
        }

    override fun getClickConsumer(): Consumer<MouseEvent> = Consumer { event ->
        val group = ActionManager.getInstance().getAction("SecretKeeper.Group") as ActionGroup
        val popup = JBPopupFactory.getInstance().createActionGroupPopup(
            "SecretKeeper",
            group,
            DataManager.getInstance().getDataContext(event.component),
            JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
            false,
        )
        popup.show(RelativePoint(event.component, Point(0, -popup.content.preferredSize.height)))
    }
}
