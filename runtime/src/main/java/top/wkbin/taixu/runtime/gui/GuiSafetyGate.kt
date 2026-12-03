package top.wkbin.taixu.runtime.gui

import kotlin.math.max

/**
 * 宿主机 GUI 操作的运行期安全门禁。
 *
 * 与 [HostGuiController] 协同工作：
 * - [recordObservation] 记录最近一次真实屏幕观测（前台包名、顶部标题、输入框分布）；
 * - [evaluate] 在手势/文本输入/应用跳转前执行硬规则拦截或敏感确认校验；
 * - [maskTextIfSecret] 对秘密输入内容进行强制掩码，防止密码或验证码泄漏到日志与悬浮 HUD。
 */
class GuiSafetyGate(
    private val ownPackageName: String,
    initialMode: GuiSafetyMode = GuiSafetyMode.TASK,
    initialUnlocks: GuiSafetyUnlocks = GuiSafetyUnlocks(),
) {
    data class ScreenSnapshot(
        val packageName: String,
        val titles: List<String>,
        val hasSecretEditable: Boolean,
        val nodes: List<GuiNode>,
    )

    @Volatile
    var mode: GuiSafetyMode = initialMode
        private set

    @Volatile
    var unlocks: GuiSafetyUnlocks = initialUnlocks
        private set

    @Volatile
    private var turnApproved: Boolean = false

    @Volatile
    private var lastScreen: ScreenSnapshot? = null

    @Volatile
    internal var turnEpoch: Long = 0L
        private set

    fun configure(
        newMode: GuiSafetyMode? = null,
        newUnlocks: GuiSafetyUnlocks? = null,
        taskBusy: Boolean = false,
    ): Boolean {
        if (newUnlocks != null && newUnlocks.lifts(unlocks) && taskBusy) {
            return false
        }
        newMode?.let { mode = it }
        newUnlocks?.let { unlocks = it }
        return true
    }

    fun grantTurnApproval() {
        turnApproved = true
    }

    fun resetTurn() {
        turnApproved = false
        lastScreen = null
        turnEpoch += 1L
    }

    fun recordObservation(observation: ScreenObservation) {
        val screenHeight = max(
            observation.nodes.maxOfOrNull { it.bounds.bottom } ?: 0,
            1920,
        )
        val titles = GuiSafetyRules.extractTopTitles(observation.nodes, screenHeight)
        val hasSecret = observation.nodes.any { node ->
            node.editable && GuiSafetyRules.isSecretField(
                label = node.text.ifBlank { node.contentDesc },
                resourceId = node.resourceId,
                className = node.className,
            )
        }
        lastScreen = ScreenSnapshot(
            packageName = observation.packageName,
            titles = titles,
            hasSecretEditable = hasSecret,
            nodes = observation.nodes,
        )
    }

    fun evaluateAction(action: GuiPrimitive): GuiSafetyVerdict {
        val screen = lastScreen
        val pkg = screen?.packageName
        if (pkg != null) {
            if (pkg == ownPackageName && !unlocks.allowOwnApp) {
                return GuiSafetyVerdict(
                    kind = GuiSafetyVerdictKind.BLOCK_OWN_APP,
                    reason = "安全拦截：禁止操作太墟自身界面（$pkg）",
                )
            }
            if (GuiSafetyRules.isProtectedPage(pkg, screen.titles) && !unlocks.allowSystemPages) {
                return GuiSafetyVerdict(
                    kind = GuiSafetyVerdictKind.BLOCK_PROTECTED_PAGE,
                    reason = "安全拦截：当前处于系统受保护页面（$pkg），请由用户亲自操作",
                )
            }
        }
        if (action is GuiPrimitive.PasteText && isCurrentSecretTarget(screen)) {
            if (!unlocks.allowSecretFields) {
                return GuiSafetyVerdict(
                    kind = GuiSafetyVerdictKind.BLOCK_SECRET_FIELD,
                    reason = "安全拦截：检测到密码/验证码输入框，禁止自动填入",
                )
            }
        }
        val targetNode = findTargetNode(action, screen)
        val label = targetNode?.let { it.text.ifBlank { it.contentDesc } }
        val hit = GuiSafetyRules.detectSensitiveConfirmWord(label, targetNode?.resourceId)
        if (hit != null && needsConfirmation()) {
            return GuiSafetyVerdict(
                kind = GuiSafetyVerdictKind.REQUIRE_CONFIRM,
                reason = "检测到敏感操作「$hit」，需要用户确认后继续",
                matchedTerm = hit,
            )
        }
        return GuiSafetyVerdict(GuiSafetyVerdictKind.ALLOW)
    }

    /**
     * 先执行确定性安全评估；若命中需确认的敏感动作（[GuiSafetyVerdictKind.REQUIRE_CONFIRM]），
     * 则挂起等待 [prompter]（如横幅通知「允许一次 / 本轮允许 / 拒绝」）的用户抉择。
     * 硬拦截类规则（自身界面 / 受保护页 / 密码字段）绝不会弹窗绕过。
     */
    suspend fun evaluateAndConfirm(
        action: GuiPrimitive,
        prompter: GuiConfirmPrompter?,
    ): GuiSafetyVerdict {
        val verdict = evaluateAction(action)
        if (verdict.kind != GuiSafetyVerdictKind.REQUIRE_CONFIRM || prompter == null) {
            return verdict
        }
        return when (prompter.requestConfirmation(verdict, lastScreen?.packageName, allowRound = mode == GuiSafetyMode.TASK)) {
            GuiConfirmDecision.ALLOW_ONCE -> GuiSafetyVerdict(GuiSafetyVerdictKind.ALLOW)
            GuiConfirmDecision.ALLOW_ROUND -> {
                grantTurnApproval()
                GuiSafetyVerdict(GuiSafetyVerdictKind.ALLOW)
            }
            GuiConfirmDecision.DENY -> verdict.copy(
                reason = "用户拒绝了敏感操作「${verdict.matchedTerm.orEmpty()}」",
            )
            GuiConfirmDecision.UNAVAILABLE -> verdict
        }
    }

    fun evaluateTargetPackage(packageName: String?): GuiSafetyVerdict {
        val pkg = packageName?.trim()?.takeIf { it.isNotEmpty() } ?: return GuiSafetyVerdict(GuiSafetyVerdictKind.ALLOW)
        if (pkg == ownPackageName && !unlocks.allowOwnApp) {
            return GuiSafetyVerdict(
                kind = GuiSafetyVerdictKind.BLOCK_OWN_APP,
                reason = "安全拦截：禁止调起或操作太墟自身界面（$pkg）",
            )
        }
        if (pkg in GuiSafetyRules.PROTECTED_PACKAGES && !unlocks.allowSystemPages) {
            return GuiSafetyVerdict(
                kind = GuiSafetyVerdictKind.BLOCK_PROTECTED_PAGE,
                reason = "安全拦截：禁止直接驱动系统安全/授权组件（$pkg）",
            )
        }
        return GuiSafetyVerdict(GuiSafetyVerdictKind.ALLOW)
    }

    fun isCurrentSecretTarget(screen: ScreenSnapshot? = lastScreen): Boolean =
        screen?.hasSecretEditable == true

    /**
     * 评估来自 `GuiSecretVault` 的 `type_secret(secret_id)` 注入：
     * 明文由用户在本地设置预存且不经过模型，因此放行密码框限制，但仍严守自身界面与系统受保护页红线。
     */
    fun evaluateSecretVaultInjection(): GuiSafetyVerdict {
        val screen = lastScreen
        val pkg = screen?.packageName
        if (pkg != null) {
            if (pkg == ownPackageName && !unlocks.allowOwnApp) {
                return GuiSafetyVerdict(
                    kind = GuiSafetyVerdictKind.BLOCK_OWN_APP,
                    reason = "安全拦截：禁止操作太墟自身界面（$pkg）",
                )
            }
            if (GuiSafetyRules.isProtectedPage(pkg, screen.titles) && !unlocks.allowSystemPages) {
                return GuiSafetyVerdict(
                    kind = GuiSafetyVerdictKind.BLOCK_PROTECTED_PAGE,
                    reason = "安全拦截：当前处于系统受保护页面（$pkg），请由用户亲自操作",
                )
            }
        }
        return GuiSafetyVerdict(GuiSafetyVerdictKind.ALLOW)
    }

    fun maskTextIfSecret(text: String): String =
        if (isCurrentSecretTarget()) GuiSafetyRules.SECRET_MASK else text

    private fun needsConfirmation(): Boolean = when (mode) {
        GuiSafetyMode.ASK -> true
        GuiSafetyMode.TASK -> !turnApproved
        GuiSafetyMode.ALWAYS -> false
    }

    private fun findTargetNode(action: GuiPrimitive, screen: ScreenSnapshot?): GuiNode? {
        if (screen == null) return null
        val point = when (action) {
            is GuiPrimitive.Tap -> action.x to action.y
            is GuiPrimitive.DoubleTap -> action.x to action.y
            is GuiPrimitive.LongPress -> action.x to action.y
            else -> return null
        }
        return screen.nodes
            .filter { it.bounds.contains(point.first, point.second) }
            .minByOrNull { it.bounds.width().toLong() * it.bounds.height().toLong() }
    }
}
