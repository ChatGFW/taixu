package top.wkbin.taixu.harness.diagnostics

/**
 * 相邻模型请求块级差异定位器：根据脱敏后的 `(label, sha256)` 序列计算首个发生变化的块，
 * 便于快速定位前缀缓存失效原因（不保存任何明文提示词）。
 *
 * Adapted from wangzan101/Mika (Apache-2.0, commit fa9e538).
 */
object RequestBlockDiff {
    private const val LOCAL_GOVERNANCE_LABEL = "context_governance (local)"

    /** 从快照分区列表中提取参与前缀对比的 `(label, fingerprint)` 序列。 */
    fun extractBlocks(sections: List<RequestContextSection>): List<Pair<String, String>> =
        sections.mapNotNull { section ->
            if (section.label == LOCAL_GOVERNANCE_LABEL) return@mapNotNull null
            val fp = section.fingerprint ?: return@mapNotNull null
            section.label to fp
        }

    /**
     * 计算相邻两次请求的首个变化块描述：
     * - `"first"`：首条请求（无上一条基线）；
     * - `"same"`：所有块完全一致；
     * - `"append <label>"`：前缀完全一致，仅在末尾追加新块；
     * - `"removed <label>"`：块被删除或缩短；
     * - `"<label>"`：该位置内容或顺序发生变化。
     */
    fun firstChangedBlock(
        previous: List<Pair<String, String>>?,
        current: List<Pair<String, String>>,
    ): String {
        if (previous == null) return "first"
        val shared = minOf(previous.size, current.size)
        val prefix = (0 until shared).firstOrNull { previous[it] != current[it] } ?: shared
        return when {
            prefix == current.size && prefix == previous.size -> "same"
            prefix == previous.size -> "append ${current[prefix].first}"
            prefix == current.size -> "removed ${previous[prefix].first}"
            previous[prefix].first != current[prefix].first &&
                current.none { it.first == previous[prefix].first } -> "removed ${previous[prefix].first}"
            else -> current[prefix].first
        }
    }
}
