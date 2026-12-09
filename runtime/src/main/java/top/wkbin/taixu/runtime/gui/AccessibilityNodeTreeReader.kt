package top.wkbin.taixu.runtime.gui

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import top.wkbin.taixu.core.common.text.safeTake

/**
 * 内存级无障碍节点树直读器（对齐 Twoyi 0.7.5 `readTree -> RawDeviceState` 混合感知）：
 * - 主屏（`displayId = 0`）直接读取 `windows` / `rootInActiveWindow`，将耗时从 `uiautomator dump` 的 1–2s 降至毫秒级；
 * - 分身虚拟屏（`displayId > 0`，Android 11+）经 `windowsOnAllDisplays` 定向抓取指定虚拟屏窗口树；
 * - 遇到自绘游戏/空白树时返回 null，由调用方无缝回退 `uiautomator dump` 或纯截图坐标模式。
 */
object AccessibilityNodeTreeReader {
    private const val MAX_DEPTH = 48
    private const val MAX_NODES = 600

    fun readDisplayObservation(
        service: AccessibilityService,
        displayId: Int = Display.DEFAULT_DISPLAY,
        onlyInteractive: Boolean = true,
    ): ScreenObservation? = runCatching {
        val windows = resolveWindowsForDisplay(service, displayId)
        val collected = ArrayList<GuiNode>(64)
        var primaryPkg = ""
        var primaryTitle = ""

        if (windows.isNotEmpty()) {
            val ordered = windows.sortedWith(
                compareByDescending<AccessibilityWindowInfo> { it.isActive }
                    .thenByDescending { it.isFocused }
                    .thenByDescending { it.layer },
            )
            for (window in ordered) {
                if (window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                val root = window.root ?: continue
                val rootPkg = root.packageName?.toString().orEmpty()
                if (primaryPkg.isBlank() && rootPkg.isNotBlank() && window.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    primaryPkg = rootPkg
                    primaryTitle = window.title?.toString().orEmpty()
                }
                walkNode(root, depth = 0, onlyInteractive = onlyInteractive, out = collected)
                if (collected.size >= MAX_NODES) break
            }
        } else if (displayId == Display.DEFAULT_DISPLAY) {
            val root = service.rootInActiveWindow ?: return@runCatching null
            primaryPkg = root.packageName?.toString().orEmpty()
            walkNode(root, depth = 0, onlyInteractive = onlyInteractive, out = collected)
        }

        if (collected.isEmpty()) return@runCatching null
        if (primaryPkg.isBlank()) {
            primaryPkg = collected.firstOrNull { it.packageName.isNotBlank() }?.packageName.orEmpty()
        }
        ScreenObservation(
            packageName = primaryPkg,
            activityName = primaryTitle,
            nodes = collected,
        )
    }.getOrNull()

    private fun resolveWindowsForDisplay(
        service: AccessibilityService,
        displayId: Int,
    ): List<AccessibilityWindowInfo> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val byDisplay = runCatching { service.windowsOnAllDisplays }.getOrNull()
            if (byDisplay != null) {
                val list = byDisplay.get(displayId)
                if (!list.isNullOrEmpty()) return list
                if (displayId != Display.DEFAULT_DISPLAY) return emptyList()
            }
        }
        return if (displayId == Display.DEFAULT_DISPLAY) {
            runCatching { service.windows }.getOrNull().orEmpty()
        } else {
            emptyList()
        }
    }

    private fun walkNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        onlyInteractive: Boolean,
        out: MutableList<GuiNode>,
    ) {
        if (depth > MAX_DEPTH || out.size >= MAX_NODES) return
        if (!node.isVisibleToUser) return

        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val rawText = node.text?.toString()?.trim().orEmpty()
        val text = if (node.isPassword) {
            ""
        } else {
            rawText.ifEmpty {
                AccessibilityEventTextCache.textFor(node)?.trim().orEmpty()
            }
        }
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            node.hintText?.toString()?.trim().orEmpty()
        } else {
            ""
        }
        val effectiveDesc = when {
            desc.isNotBlank() -> desc
            hint.isNotBlank() && hint != text -> hint
            else -> ""
        }
        val resourceId = node.viewIdResourceName?.trim().orEmpty()
        val className = node.className?.toString()?.trim().orEmpty()
        val pkg = node.packageName?.toString()?.trim().orEmpty()
        val clickable = node.isClickable || node.isLongClickable || node.isCheckable
        val scrollable = node.isScrollable
        val editable = node.isEditable
        val hasContent = text.isNotBlank() || effectiveDesc.isNotBlank() || editable
        val actionable = clickable || scrollable || editable || hasContent

        if (bounds.width() > 0 && bounds.height() > 0 && (!onlyInteractive || actionable)) {
            out += GuiNode(
                id = out.size,
                text = if (node.isPassword) "" else text,
                contentDesc = effectiveDesc,
                resourceId = resourceId,
                className = className,
                packageName = pkg,
                clickable = clickable,
                scrollable = scrollable,
                editable = editable,
                bounds = bounds,
            )
        }

        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (out.size >= MAX_NODES) break
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            walkNode(child, depth + 1, onlyInteractive, out)
        }
    }

    /**
     * 将物理像素坐标的 [GuiNode] 格式化为分身操作模型可直接引用的索引列表（同时附 0..1000 归一化中心点）。
     */
    fun formatIndexedForPhoneAgent(
        observation: ScreenObservation,
        displayWidth: Int,
        displayHeight: Int,
        maxNodes: Int = 60,
    ): String {
        if (observation.nodes.isEmpty() || displayWidth <= 1 || displayHeight <= 1) return ""
        val w = (displayWidth - 1).coerceAtLeast(1)
        val h = (displayHeight - 1).coerceAtLeast(1)
        return buildString {
            if (observation.packageName.isNotBlank()) {
                append("当前应用：").append(observation.packageName)
                if (observation.activityName.isNotBlank()) {
                    append("（").append(observation.activityName.safeTake(40)).append('）')
                }
                appendLine()
            }
            appendLine("可见控件索引（优先传 index，无目标时再用截图坐标）：")
            observation.nodes.take(maxNodes).forEach { node ->
                val rx = ((node.centerX.toLong() * 1000L) / w).coerceIn(0L, 1000L)
                val ry = ((node.centerY.toLong() * 1000L) / h).coerceIn(0L, 1000L)
                append("[#").append(node.id).append("] ")
                val safeText = ScreenPiiMasker.mask(node.text).replace('\n', ' ').safeTake(48)
                val safeDesc = ScreenPiiMasker.mask(node.contentDesc).replace('\n', ' ').safeTake(48)
                if (safeText.isNotBlank()) append("text=\"").append(safeText).append("\" ")
                if (safeDesc.isNotBlank() && safeDesc != safeText) append("desc=\"").append(safeDesc).append("\" ")
                val shortId = node.resourceId.substringAfterLast('/')
                if (shortId.isNotBlank()) append("id=").append(shortId).append(' ')
                if (node.editable) append("editable ")
                else if (node.clickable) append("clickable ")
                if (node.scrollable) append("scrollable ")
                append("@[").append(rx).append(',').append(ry).appendLine("]")
            }
            if (observation.nodes.size > maxNodes) {
                append("… 其余 ").append(observation.nodes.size - maxNodes).append(" 个控件已折叠")
            }
        }.trimEnd()
    }
}
