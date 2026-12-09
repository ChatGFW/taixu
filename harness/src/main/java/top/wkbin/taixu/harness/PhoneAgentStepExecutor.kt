package top.wkbin.taixu.harness

import kotlinx.coroutines.delay
import top.wkbin.taixu.core.datastore.GuiSecretVault
import top.wkbin.taixu.runtime.gui.GuiKey
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.GuiPrimitive
import top.wkbin.taixu.runtime.gui.ScreenObservation
import top.wkbin.taixu.runtime.virtualdisplay.PhoneTaskControl
import top.wkbin.taixu.runtime.virtualdisplay.VirtualDisplayCoordinator
import top.wkbin.taixu.runtime.virtualdisplay.VirtualScreenToolkit

/**
 * 分身单步动作执行器（自 [PhoneAgentPilot] 拆出以严守 maxFileLines=400）：
 * - 支持 `index=N` 从当轮无障碍控件树直接取物理像素中心点 `(centerX, centerY)`，消除 0..1000 舍入误差；
 * - 支持 `Type` / `TypeSecret` 携带 `index` 时先自动点击目标输入框聚焦，再安全写入文本；
 * - 支持 `TypeSecret` 从 [GuiSecretVault] 零明文解析凭据并填入。
 */
internal class PhoneAgentStepExecutor(
    private val coordinator: VirtualDisplayCoordinator,
    private val toolkit: VirtualScreenToolkit,
    private val services: PhoneAgentServices?,
) {
    data class ActionExecOutcome(
        val success: Boolean,
        val message: String,
        val resolvedRelativePoint: Pair<Int, Int>? = null,
        val resolvedNode: GuiNode? = null,
    )

    suspend fun perform(
        session: String,
        action: PhoneAgentAction,
        size: Pair<Int, Int>,
        observation: ScreenObservation?,
        task: PhoneTaskControl,
        version: Long,
    ): ActionExecOutcome {
        val canInject = { task.isCurrent(version) }
        suspend fun executePrimitive(primitive: GuiPrimitive): top.wkbin.taixu.runtime.gui.GuiExecResult {
            if (primitive is GuiPrimitive.Tap || primitive is GuiPrimitive.DoubleTap ||
                primitive is GuiPrimitive.LongPress || primitive is GuiPrimitive.Swipe
            ) {
                services?.log(session, "PointerMapping displaySize=${size.first}x${size.second} action=${phoneActionLog(action)} pixels=$primitive")
            }
            return toolkit.execute(session, primitive, canInject)
        }

        fun resolveTargetPixels(rawX: Int, rawY: Int, index: Int?): Triple<Pair<Int, Int>, Pair<Int, Int>, GuiNode?>? {
            if (index != null) {
                val node = observation?.nodes?.firstOrNull { it.id == index } ?: return null
                val relX = ((node.centerX.toLong() * 1000L) / (size.first - 1).coerceAtLeast(1)).toInt().coerceIn(0, 1000)
                val relY = ((node.centerY.toLong() * 1000L) / (size.second - 1).coerceAtLeast(1)).toInt().coerceIn(0, 1000)
                return Triple(node.centerX to node.centerY, relX to relY, node)
            }
            if (rawX !in 0..1000 || rawY !in 0..1000) return null
            val px = phoneAgentPoint(rawX, size.first)
            val py = phoneAgentPoint(rawY, size.second)
            val hitNode = observation?.nodes
                ?.filter { !it.bounds.isEmpty && it.bounds.contains(px, py) }
                ?.minByOrNull { it.bounds.width().toLong() * it.bounds.height().toLong() }
            return Triple(px to py, rawX to rawY, hitNode)
        }

        suspend fun focusIndexedFieldIfRequested(index: Int?): Triple<ActionExecOutcome?, Pair<Int, Int>?, GuiNode?> {
            if (index == null) return Triple(null, null, null)
            val node: GuiNode = observation?.nodes?.firstOrNull { it.id == index }
                ?: return Triple(ActionExecOutcome(false, "当前画面不存在 index=$index 的控件，请重新观察索引列表或改用坐标"), null, null)
            val relX = ((node.centerX.toLong() * 1000L) / (size.first - 1).coerceAtLeast(1)).toInt().coerceIn(0, 1000)
            val relY = ((node.centerY.toLong() * 1000L) / (size.second - 1).coerceAtLeast(1)).toInt().coerceIn(0, 1000)
            val tapRes = executePrimitive(GuiPrimitive.Tap(node.centerX, node.centerY))
            if (!tapRes.success) return Triple(ActionExecOutcome(false, "聚焦控件 [#$index] 失败：${tapRes.message}"), null, null)
            delay(180)
            return Triple(null, relX to relY, node)
        }

        return when (action) {
            is PhoneAgentAction.Tap -> {
                val resolved = resolveTargetPixels(action.x, action.y, action.index)
                    ?: return ActionExecOutcome(false, "找不到 index=${action.index} 的控件，请核对当前索引列表")
                val res = executePrimitive(GuiPrimitive.Tap(resolved.first.first, resolved.first.second))
                ActionExecOutcome(res.success, res.message, resolved.second, resolved.third)
            }
            is PhoneAgentAction.DoubleTap -> {
                val resolved = resolveTargetPixels(action.x, action.y, action.index)
                    ?: return ActionExecOutcome(false, "找不到 index=${action.index} 的控件，请核对当前索引列表")
                val res = executePrimitive(GuiPrimitive.DoubleTap(resolved.first.first, resolved.first.second))
                ActionExecOutcome(res.success, res.message, resolved.second, resolved.third)
            }
            is PhoneAgentAction.LongPress -> {
                val resolved = resolveTargetPixels(action.x, action.y, action.index)
                    ?: return ActionExecOutcome(false, "找不到 index=${action.index} 的控件，请核对当前索引列表")
                val res = executePrimitive(GuiPrimitive.LongPress(resolved.first.first, resolved.first.second))
                ActionExecOutcome(res.success, res.message, resolved.second, resolved.third)
            }
            is PhoneAgentAction.Swipe -> {
                val res = executePrimitive(
                    GuiPrimitive.Swipe(
                        phoneAgentPoint(action.x1, size.first),
                        phoneAgentPoint(action.y1, size.second),
                        phoneAgentPoint(action.x2, size.first),
                        phoneAgentPoint(action.y2, size.second),
                    ),
                )
                ActionExecOutcome(res.success, res.message)
            }
            is PhoneAgentAction.Type -> {
                val (focusErr, focusRel, focusNode) = focusIndexedFieldIfRequested(action.index)
                if (focusErr != null) return focusErr
                val res = toolkit.setText(session, action.text, canInject)
                ActionExecOutcome(res.success, res.message, focusRel, focusNode)
            }
            is PhoneAgentAction.TypeSecret -> {
                val vault = services?.secretVault
                    ?: return ActionExecOutcome(false, "零明文凭据保险箱未初始化")
                val secret = vault.resolveSecret(action.secretId)
                    ?: return ActionExecOutcome(false, "未找到凭据 ID「${action.secretId}」，请检查可用凭据列表或改用 Take_over")
                val (focusErr, focusRel, focusNode) = focusIndexedFieldIfRequested(action.index)
                if (focusErr != null) return focusErr
                val res = toolkit.typeSecret(session, secret, canInject)
                ActionExecOutcome(res.success, "${res.message} (id=${action.secretId})", focusRel, focusNode)
            }
            is PhoneAgentAction.Launch -> {
                val requested = action.app.trim()
                val pkg = resolveLaunchablePackage(requested, coordinator.installedApps())
                    ?: return ActionExecOutcome(false, "找不到应用「$requested」。请点击桌面上的图标，或改用包名。")
                if (!canInject()) return ActionExecOutcome(false, "应用启动已中止：任务暂停或画面失效")
                val ok = coordinator.launchApp(session, pkg)
                ActionExecOutcome(ok, if (ok) "启动 $pkg" else "启动失败 $pkg")
            }
            PhoneAgentAction.Back -> {
                val res = executePrimitive(GuiPrimitive.Key(GuiKey.BACK))
                ActionExecOutcome(res.success, res.message)
            }
            PhoneAgentAction.Home -> {
                val res = executePrimitive(GuiPrimitive.Key(GuiKey.HOME))
                ActionExecOutcome(res.success, res.message)
            }
            is PhoneAgentAction.Wait -> ActionExecOutcome(true, "等待页面 ${action.durationMs}ms")
            is PhoneAgentAction.Note -> ActionExecOutcome(true, "记录：${action.message}")
            is PhoneAgentAction.Finish, is PhoneAgentAction.TakeOver -> ActionExecOutcome(false, "这个动作不能注入")
        }
    }
}

internal fun phoneActionLabel(action: PhoneAgentAction): String = when (action) {
    is PhoneAgentAction.Tap -> if (action.index != null) "点击控件 [#${action.index}]" else "点击"
    is PhoneAgentAction.DoubleTap -> if (action.index != null) "双击控件 [#${action.index}]" else "双击"
    is PhoneAgentAction.LongPress -> if (action.index != null) "长按控件 [#${action.index}]" else "长按"
    is PhoneAgentAction.Swipe -> "滑动"
    is PhoneAgentAction.Type -> "输入「${action.text.take(16)}」"
    is PhoneAgentAction.TypeSecret -> "填入凭据「${action.secretId}」"
    is PhoneAgentAction.Launch -> "打开 ${action.app}"
    PhoneAgentAction.Back -> "返回"
    PhoneAgentAction.Home -> "回桌面"
    is PhoneAgentAction.Wait -> "等待页面"
    is PhoneAgentAction.Note -> "记录"
    is PhoneAgentAction.Finish -> "完成"
    is PhoneAgentAction.TakeOver -> "请你接手"
}

/**
 * 优先用手机模型 <think> 里的一句人话当步骤标题，没有再退回动作中文标签。
 */
internal fun phoneAgentStepTitle(raw: String, action: PhoneAgentAction): String {
    val think = Regex("(?s)<think>(.*?)</think>").find(raw)?.groupValues?.get(1)
        ?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotBlank() }
        ?.take(40)
    return think?.takeIf { it.isNotBlank() } ?: phoneActionLabel(action)
}
