package top.wkbin.taixu.runtime.gui

/**
 * 安全的本地弹窗/权限条自动消解候选查找器。
 *
 * 借鉴 dsh-Go `LocalDismissCandidates` 的纯白名单与受保护页拦截策略：
 * 仅命中明确、非破坏性、非开关类的确认/关闭按钮，且绝不在自身应用或受保护页上触发，
 * 由上层动作循环自主决定是否点击。
 */
object GuiAutoDismissFinder {

    data class Candidate(
        val node: GuiNode,
        val label: String,
        val centerX: Int,
        val centerY: Int,
    )

    private val SAFE_DISMISS_LABELS: Set<String> = setOf(
        // Android / 系统权限与通用安全提示
        "allow",
        "allow all",
        "allow only while using the app",
        "allow while using app",
        "allow while using the app",
        "while using the app",
        "only this time",
        "ok",
        "got it",
        "i see",
        "skip",
        "later",
        "not now",
        "maybe later",
        "remind me later",
        "cancel",
        "close",
        "dismiss",
        "no thanks",
        "no, thanks",
        "continue",
        "next",
        "done",
        "允许",
        "始终允许",
        "仅在使用中允许",
        "使用期间允许",
        "仅这一次",
        "本次允许",
        "好",
        "好的",
        "确定",
        "确认",
        "知道了",
        "我知道了",
        "了解",
        "跳过",
        "以后再说",
        "暂不",
        "暂不开启",
        "暂不设置",
        "取消",
        "关闭",
        "不再提示",
        "忽略",
        "继续",
        "下一步",
        "完成",
    )

    private val CHECKABLE_CLASS_SUFFIXES: Set<String> = setOf(
        "CheckBox",
        "Switch",
        "SwitchCompat",
        "MaterialSwitch",
        "RadioButton",
        "ToggleButton",
        "CompoundButton",
        "CheckedTextView",
    )

    fun findCandidate(
        observation: ScreenObservation,
        ownPackageName: String = "",
        screenHeight: Int = 2400,
    ): Candidate? {
        val currentPkg = observation.packageName.trim()
        if (ownPackageName.isNotBlank() && currentPkg.equals(ownPackageName.trim(), ignoreCase = true)) {
            return null
        }

        val topTitles = GuiSafetyRules.extractTopTitles(
            nodes = observation.nodes,
            screenHeight = screenHeight,
        )
        if (GuiSafetyRules.isProtectedPage(currentPkg, topTitles)) {
            return null
        }

        return observation.nodes
            .asSequence()
            .filter { node -> isEligibleNode(node) }
            .mapNotNull { node ->
                val rawLabel = node.text.trim().ifBlank { node.contentDesc.trim() }
                val normalized = normalizeLabel(rawLabel)
                if (normalized !in SAFE_DISMISS_LABELS) return@mapNotNull null
                if (GuiSafetyRules.detectSensitiveConfirmWord(rawLabel, node.resourceId) != null) {
                    return@mapNotNull null
                }
                if (GuiSafetyRules.isSecretField(rawLabel, node.resourceId, node.className)) {
                    return@mapNotNull null
                }
                Candidate(
                    node = node,
                    label = rawLabel,
                    centerX = node.bounds.centerX(),
                    centerY = node.bounds.centerY(),
                )
            }
            .firstOrNull()
    }

    private fun isEligibleNode(node: GuiNode): Boolean {
        if (!node.clickable || node.editable || node.bounds.isEmpty) return false
        val simpleClass = node.className.substringAfterLast('.')
        if (simpleClass in CHECKABLE_CLASS_SUFFIXES) return false
        return true
    }

    private fun normalizeLabel(raw: String): String =
        raw.trim()
            .trimEnd('.', '。', '!', '！', '?', '？', '›', '>', '»')
            .trim()
            .lowercase()
            .replace(Regex("""\s+"""), " ")
}
