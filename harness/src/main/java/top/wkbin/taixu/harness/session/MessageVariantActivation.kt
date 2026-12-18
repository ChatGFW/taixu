package top.wkbin.taixu.harness.session

/** 把当前会话游标移动到消息候选叶子并刷新投影；不做分支摘要/事件记录。 */
internal suspend fun activateMessageVariantLeaf(
    sessionId: String,
    leafId: String,
    isBusy: suspend (String) -> Boolean,
    moveTo: suspend (String, String) -> Unit,
    reload: suspend (String) -> Unit,
): Boolean {
    if (sessionId.isBlank() || isBusy(sessionId)) return false
    moveTo(sessionId, leafId)
    reload(sessionId)
    return true
}
