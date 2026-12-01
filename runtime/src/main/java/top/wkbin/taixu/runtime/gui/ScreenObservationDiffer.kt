package top.wkbin.taixu.runtime.gui

/**
 * 屏幕观察增量差分引擎（净室移植自 dsh-Go ScreenDigest）：
 * - 在同一前台应用/Activity 且控件列表顺序与数量不变时，若变动节点不超过 1/3，仅向模型输出发生变化的节点与旧编号提示，
 *   大幅削减连续界面交互的提示词 Token 消耗；
 * - 一旦页面切换、节点数量变化或大幅重排，立即回退完整节点树输出，防止模型依据过期坐标误点击。
 */
internal class ScreenObservationDiffer {
    private var seq = 0
    private var lastEpoch = Long.MIN_VALUE
    private var lastId: String? = null
    private var lastObservation: ScreenObservation? = null

    @Synchronized
    fun reset() {
        lastId = null
        lastObservation = null
    }

    @Synchronized
    fun format(
        observation: ScreenObservation,
        maxNodes: Int = 80,
        turnEpoch: Long = 0L,
    ): String {
        if (turnEpoch != lastEpoch) {
            lastEpoch = turnEpoch
            lastId = null
            lastObservation = null
        }
        val currentId = "obs#${++seq}"
        val prevId = lastId
        val prev = lastObservation
        lastId = currentId
        lastObservation = observation

        if (prev == null ||
            prevId == null ||
            prev.packageName != observation.packageName ||
            prev.activityName != observation.activityName ||
            prev.nodes.isEmpty() ||
            observation.nodes.isEmpty() ||
            prev.nodes.size != observation.nodes.size
        ) {
            return formatFullSummary(observation, maxNodes)
        }

        val changed = observation.nodes.indices.filter { idx ->
            nodeKey(prev.nodes[idx]) != nodeKey(observation.nodes[idx])
        }
        if (changed.isEmpty()) {
            return buildString {
                appendLine("【当前前台应用】${observation.packageName} (Activity: ${observation.activityName})")
                append("（与 $prevId 完全一致，共 ${observation.nodes.size} 个节点，坐标未变）")
            }
        }
        if (changed.size * 3 > observation.nodes.size) {
            return formatFullSummary(observation, maxNodes)
        }

        return buildString {
            appendLine("【当前前台应用】${observation.packageName} (Activity: ${observation.activityName})")
            appendLine("【屏幕增量变化】(相对 $prevId，共 ${observation.nodes.size} 个节点；以下 ${changed.size} 项有更新)")
            changed.forEach { idx ->
                appendLine("- ${observation.nodes[idx].toCompactString()}")
            }
            append("（仅列变化：其余 ${observation.nodes.size - changed.size} 项与 $prevId 相同，坐标不变）")
        }
    }

    private fun nodeKey(node: GuiNode): String = buildString {
        append(node.id).append('|')
        append(node.text).append('|')
        append(node.contentDesc).append('|')
        append(node.resourceId).append('|')
        append(node.clickable).append('|')
        append(node.scrollable).append('|')
        append(node.editable).append('|')
        append(node.bounds.left).append(',').append(node.bounds.top).append(',')
        append(node.bounds.right).append(',').append(node.bounds.bottom)
    }

    companion object {
        fun formatFullSummary(observation: ScreenObservation, maxNodes: Int = 80): String = buildString {
            appendLine("【当前前台应用】${observation.packageName} (Activity: ${observation.activityName})")
            if (observation.nodes.isEmpty()) {
                appendLine("【屏幕控件】当前界面未检测到交互节点或正在加载动画中")
            } else {
                val shown = selectForDisplay(observation.nodes, maxNodes)
                appendLine("【交互与可视节点】(共 ${observation.nodes.size} 个，展示 ${shown.size} 个；id 省略包名前缀，@x,y 为控件中心坐标可直接用于点击)")
                shown.forEach { node ->
                    appendLine("- ${node.toCompactString()}")
                }
                if (shown.size < observation.nodes.size) {
                    appendLine("[其余 ${observation.nodes.size - shown.size} 个节点已省略（可交互控件优先保留）...]")
                }
            }
        }

        private fun selectForDisplay(nodes: List<GuiNode>, maxNodes: Int): List<GuiNode> {
            if (nodes.size <= maxNodes) return nodes
            val interactive = nodes.filter { it.editable || it.clickable || it.scrollable }
            if (interactive.size >= maxNodes) return interactive.take(maxNodes)
            val keepIds = interactive.mapTo(HashSet()) { it.id }
            val textBudget = maxNodes - keepIds.size
            nodes.asSequence()
                .filter { it.id !in keepIds }
                .take(textBudget)
                .forEach { keepIds.add(it.id) }
            return nodes.filter { it.id in keepIds }
        }
    }
}
