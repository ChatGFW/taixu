package top.wkbin.taixu.ui.chat

import top.wkbin.taixu.harness.session.BranchTreeNode
import top.wkbin.taixu.harness.session.ConversationBranch
import top.wkbin.taixu.harness.session.ConversationBranchKind
import top.wkbin.taixu.harness.session.SessionTreeStore

/** 分支树当前节点 → 顶栏展示用模型（id/laneName 为会话 id，仅用于展示，不参与 lane 切换）。 */
internal fun BranchTreeNode.toConversationBranch(): ConversationBranch = ConversationBranch(
    id = laneName,
    name = name,
    laneName = laneName.takeIf { kind != ConversationBranchKind.MAIN },
    leafId = leafId,
    depth = messageCount,
    preview = "",
    updatedAt = updatedAt,
    kind = kind,
    isCurrent = true,
    isBusy = isBusy,
    faulted = faulted,
    toolCallCount = toolCallCount,
)
