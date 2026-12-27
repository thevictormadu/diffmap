package dev.codemap.ui

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.wm.ToolWindowManager

private fun window(project: Project) = ToolWindowManager.getInstance(project).getToolWindow("Code Map")

internal fun isWindowOpen(project: Project) = window(project)?.isVisible == true

/** The text may come from an AI tool's error, so it is never read as HTML. */
internal fun showNotification(project: Project, title: String, text: String) {
    val notification = NotificationGroupManager.getInstance().getNotificationGroup("Code Map")
        .createNotification(title, StringUtil.escapeXmlEntities(text), NotificationType.INFORMATION)
    if (!isWindowOpen(project)) notification.addAction(DumbAwareAction.create("Show Map") {
        notification.expire()
        window(project)?.activate(null)
    })
    notification.notify(project)
}
