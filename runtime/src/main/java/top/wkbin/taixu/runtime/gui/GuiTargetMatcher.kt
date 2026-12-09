package top.wkbin.taixu.runtime.gui

import android.graphics.Rect
import kotlin.math.hypot

/**
 * 动作派发前的本地目标一致性校验与微小位移重定位。
 *
 * 借鉴 dsh-Go `DispatchTargetMatch` 的防误触思路：
 * 派发前用最新的界面观测核对期望目标是否仍在原位或仅发生小幅偏移；
 * 若目标已被替换（如弹窗/权限确认覆盖原按钮）或消失，则拒绝派发。
 */
object GuiTargetMatcher {

    /**
     * 动作规划阶段记录的预期目标特征。
     */
    data class Identity(
        val text: String = "",
        val contentDesc: String = "",
        val resourceId: String = "",
        val className: String = "",
        val packageName: String = "",
        val centerX: Int,
        val centerY: Int,
        val width: Int = 0,
        val height: Int = 0,
        val clickable: Boolean = false,
        val editable: Boolean = false,
        val scrollable: Boolean = false,
    ) {
        fun primaryLabel(): String = text.trim().ifBlank { contentDesc.trim() }
    }

    sealed interface Result {
        data class Matched(
            val resolvedX: Int,
            val resolvedY: Int,
            val drifted: Boolean,
            val currentLabel: String,
            val currentResourceId: String,
            val matchedNode: GuiNode,
        ) : Result

        data class Replaced(
            val reason: String,
            val currentLabel: String,
            val currentResourceId: String,
        ) : Result

        data object Gone : Result
    }

    fun fromNode(node: GuiNode, packageFallback: String = ""): Identity =
        Identity(
            text = node.text,
            contentDesc = node.contentDesc,
            resourceId = node.resourceId,
            className = node.className,
            packageName = node.packageName.ifBlank { packageFallback },
            centerX = node.bounds.centerX(),
            centerY = node.bounds.centerY(),
            width = node.bounds.width(),
            height = node.bounds.height(),
            clickable = node.clickable,
            editable = node.editable,
            scrollable = node.scrollable,
        )

    fun resolve(
        expected: Identity,
        observation: ScreenObservation,
        maxDriftPx: Int = DEFAULT_MAX_DRIFT_PX,
    ): Result {
        val currentPkg = observation.packageName.trim()
        val expectedPkg = expected.packageName.trim()
        if (expectedPkg.isNotBlank() && currentPkg.isNotBlank() && expectedPkg != currentPkg) {
            return Result.Replaced(
                reason = "package_changed:$expectedPkg->$currentPkg",
                currentLabel = currentPkg,
                currentResourceId = "",
            )
        }

        val validNodes = observation.nodes.filter { !it.bounds.isEmpty }
        if (validNodes.isEmpty()) return Result.Gone

        val occupying = smallestContaining(validNodes, expected.centerX, expected.centerY)
        val expectedLabel = expected.primaryLabel()
        val expectedRes = expected.resourceId.trim()

        if (expectedLabel.isBlank() && expectedRes.isBlank()) {
            return resolveUnlabeled(expected, occupying, validNodes, maxDriftPx)
        }

        val scored = validNodes.mapNotNull { node ->
            val score = matchScore(expected, expectedLabel, expectedRes, node)
            if (score <= 0) null else Candidate(node, score, distanceTo(expected, node.bounds))
        }.sortedWith(
            compareByDescending<Candidate> { it.score }
                .thenBy { it.distance },
        )

        val best = scored.firstOrNull()
        if (best != null && best.distance <= maxDriftPx.toDouble()) {
            val node = best.node
            if (becameDangerousReplacement(expected, node)) {
                return Result.Replaced(
                    reason = "safety_escalated",
                    currentLabel = nodePrimaryLabel(node),
                    currentResourceId = node.resourceId,
                )
            }
            val cx = node.bounds.centerX()
            val cy = node.bounds.centerY()
            return Result.Matched(
                resolvedX = cx,
                resolvedY = cy,
                drifted = cx != expected.centerX || cy != expected.centerY,
                currentLabel = nodePrimaryLabel(node),
                currentResourceId = node.resourceId,
                matchedNode = node,
            )
        }

        if (occupying != null) {
            return Result.Replaced(
                reason = "target_replaced_at_point",
                currentLabel = nodePrimaryLabel(occupying),
                currentResourceId = occupying.resourceId,
            )
        }
        return Result.Gone
    }

    fun refusalMessage(result: Result): String = when (result) {
        is Result.Matched -> ""
        is Result.Replaced -> {
            val maskedLabel = ScreenPiiMasker.mask(result.currentLabel).ifBlank { "<unlabeled>" }
            val maskedId = ScreenPiiMasker.mask(result.currentResourceId).ifBlank { "<no-id>" }
            "操作前二次校验拦截：原目标已被替换为 '$maskedLabel' (id=$maskedId, reason=${result.reason})，已取消派发。"
        }

        Result.Gone ->
            "操作前二次校验拦截：原目标已从当前界面消失，请重新截屏或 dump 确认界面状态。"
    }

    private fun resolveUnlabeled(
        expected: Identity,
        occupying: GuiNode?,
        validNodes: List<GuiNode>,
        maxDriftPx: Int,
    ): Result {
        val candidate = occupying ?: validNodes
            .filter { sameClassFamily(expected.className, it.className) }
            .minByOrNull { distanceTo(expected, it.bounds) }
            ?.takeIf { distanceTo(expected, it.bounds) <= maxDriftPx.toDouble() }
            ?: return Result.Gone

        if (!sameClassFamily(expected.className, candidate.className) ||
            becameDangerousReplacement(expected, candidate)
        ) {
            return Result.Replaced(
                reason = "unlabeled_target_changed",
                currentLabel = nodePrimaryLabel(candidate),
                currentResourceId = candidate.resourceId,
            )
        }
        val cx = candidate.bounds.centerX()
        val cy = candidate.bounds.centerY()
        return Result.Matched(
            resolvedX = cx,
            resolvedY = cy,
            drifted = cx != expected.centerX || cy != expected.centerY,
            currentLabel = nodePrimaryLabel(candidate),
            currentResourceId = candidate.resourceId,
            matchedNode = candidate,
        )
    }

    private fun matchScore(
        expected: Identity,
        expectedLabel: String,
        expectedRes: String,
        node: GuiNode,
    ): Int {
        val nodeLabel = nodePrimaryLabel(node)
        val nodeRes = node.resourceId.trim()
        val resMatch = expectedRes.isNotBlank() && nodeRes == expectedRes
        val labelExact = expectedLabel.isNotBlank() && nodeLabel.equals(expectedLabel, ignoreCase = true)
        val labelContained = expectedLabel.isNotBlank() && nodeLabel.isNotBlank() &&
            !resMatch &&
            (nodeLabel.contains(expectedLabel, ignoreCase = true) ||
                expectedLabel.contains(nodeLabel, ignoreCase = true))

        var score = 0
        if (resMatch) score += 4
        if (labelExact) score += 4
        else if (labelContained) score += 1
        if (score == 0) return 0

        if (expectedLabel.isNotBlank() && expectedRes.isNotBlank() && resMatch && !labelExact && !labelContained && nodeLabel.isNotBlank()) {
            // 同 resourceId（如列表复用的按钮）但文字完全变了，不能算同一目标
            return 0
        }
        if (expected.className.isNotBlank() && node.className.isNotBlank() &&
            sameClassFamily(expected.className, node.className)
        ) {
            score += 1
        }
        return score
    }

    private fun becameDangerousReplacement(expected: Identity, current: GuiNode): Boolean {
        val expectedConfirm = GuiSafetyRules.detectSensitiveConfirmWord(
            label = expected.primaryLabel(),
            resourceId = expected.resourceId,
        )
        val currentLabel = nodePrimaryLabel(current)
        val currentConfirm = GuiSafetyRules.detectSensitiveConfirmWord(
            label = currentLabel,
            resourceId = current.resourceId,
        )
        if (expectedConfirm == null && currentConfirm != null) return true

        val expectedSecret = GuiSafetyRules.isSecretField(
            label = expected.primaryLabel(),
            resourceId = expected.resourceId,
            className = expected.className,
        )
        val currentSecret = GuiSafetyRules.isSecretField(
            label = currentLabel,
            resourceId = current.resourceId,
            className = current.className,
        )
        return !expectedSecret && currentSecret
    }

    private fun smallestContaining(nodes: List<GuiNode>, x: Int, y: Int): GuiNode? =
        nodes.filter { it.bounds.contains(x, y) }
            .minWithOrNull(
                compareBy<GuiNode> { !(it.clickable || it.editable) }
                    .thenBy { it.bounds.width().toLong() * it.bounds.height().toLong() },
            )

    private fun distanceTo(expected: Identity, bounds: Rect): Double =
        hypot(
            (bounds.centerX() - expected.centerX).toDouble(),
            (bounds.centerY() - expected.centerY).toDouble(),
        )

    private fun sameClassFamily(expectedClass: String, currentClass: String): Boolean {
        if (expectedClass.isBlank() || currentClass.isBlank()) return true
        return expectedClass.substringAfterLast('.')
            .equals(currentClass.substringAfterLast('.'), ignoreCase = true)
    }

    private fun nodePrimaryLabel(node: GuiNode): String =
        node.text.trim().ifBlank { node.contentDesc.trim() }

    private data class Candidate(
        val node: GuiNode,
        val score: Int,
        val distance: Double,
    )

    private const val DEFAULT_MAX_DRIFT_PX = 120
}
