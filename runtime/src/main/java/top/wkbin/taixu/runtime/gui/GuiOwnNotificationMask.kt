package top.wkbin.taixu.runtime.gui

import android.graphics.Rect

/**
 * 自身常驻通知行精准边界遮罩（净室移植自 dsh-Go `ProtectedPages.ownNotificationBounds`）：
 * 在下拉通知栏（`com.android.systemui`）中，仅定位属于本应用通知的那一行矩形，
 * 防止智能体误点或划掉太墟自身通知，同时避免一刀切屏蔽整个通知栏里的第三方内容。
 */
object GuiOwnNotificationMask {
    const val SYSTEM_UI_PACKAGE = "com.android.systemui"
    const val NOTIFICATION_ROW_SUFFIX = "expandableNotificationRow"

    fun ownNotificationBounds(
        observation: ScreenObservation,
        ownPackage: String,
        ownLabel: String = "太墟",
    ): List<Rect> {
        if (!observation.packageName.trim().equals(SYSTEM_UI_PACKAGE, ignoreCase = true)) {
            return emptyList()
        }
        val pkg = ownPackage.trim()
        val label = ownLabel.trim()
        val nodes = observation.nodes.filter { !it.bounds.isEmpty }
        if (nodes.isEmpty()) return emptyList()

        val rowContainers = nodes.filter { it.resourceId.endsWith(NOTIFICATION_ROW_SUFFIX) }
        val result = LinkedHashSet<Rect>()
        for (node in nodes) {
            val isOwnNode = (pkg.isNotEmpty() && node.packageName.equals(pkg, ignoreCase = true)) ||
                (pkg.isNotEmpty() && node.text.contains(pkg, ignoreCase = true)) ||
                (label.isNotEmpty() && (node.text.contains(label, ignoreCase = true) || node.contentDesc.contains(label, ignoreCase = true)))
            if (!isOwnNode) continue

            val enclosingRow = rowContainers
                .filter { row -> row.bounds.contains(node.bounds) || row.bounds.contains(node.centerX, node.centerY) }
                .minByOrNull { row -> row.bounds.width().toLong() * row.bounds.height().toLong() }
            result += enclosingRow?.bounds ?: node.bounds
        }
        return result.toList()
    }

    fun hitsOwnNotification(
        observation: ScreenObservation,
        ownPackage: String,
        x: Int,
        y: Int,
        ownLabel: String = "太墟",
    ): Boolean = ownNotificationBounds(observation, ownPackage, ownLabel).any { it.contains(x, y) }
}
