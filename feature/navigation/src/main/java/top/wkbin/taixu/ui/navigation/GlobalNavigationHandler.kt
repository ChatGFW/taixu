package top.wkbin.taixu.ui.navigation

import android.net.Uri
import java.io.File
import top.wkbin.taixu.core.common.navigation.AppNavigationTarget
import top.wkbin.taixu.ui.chat.ChatViewModel

/**
 * 全局外部导航事件分派器（自 [TaiXuNavHost] 拆出，严守文件行数棘轮）。
 */
internal fun dispatchGlobalNavigationTarget(
    target: AppNavigationTarget,
    navigateToAgent: () -> Unit,
    openAdbLogcat: () -> Unit,
    openAgentSettings: () -> Unit,
    openWorkflowRun: (String?) -> Unit,
    openGroupChat: (String) -> Unit,
    requestNewChat: () -> Unit,
    chatViewModel: ChatViewModel,
) {
    when (target) {
        AppNavigationTarget.AdbLogcat -> openAdbLogcat()
        is AppNavigationTarget.WorkflowRun -> {
            navigateToAgent()
            openWorkflowRun(target.executionId)
        }
        AppNavigationTarget.AgentSettings -> openAgentSettings()
        is AppNavigationTarget.SharedText -> {
            navigateToAgent()
            chatViewModel.onSharedTextReceived(target.text)
        }
        is AppNavigationTarget.SharedImages -> {
            navigateToAgent()
            val uris = target.filePaths
                .map { File(it) }
                .filter { it.isFile && it.length() > 0L }
                .map { Uri.fromFile(it) }
            if (uris.isNotEmpty()) {
                chatViewModel.onAttachmentsPicked(uris, isImage = true)
            }
            target.caption?.takeIf { it.isNotBlank() }?.let(chatViewModel::onSharedTextReceived)
        }
        is AppNavigationTarget.AgentSession -> {
            navigateToAgent()
            val groupId = target.groupId
            val sessionId = target.sessionId
            if (groupId != null) openGroupChat(groupId)
            else if (!sessionId.isNullOrBlank() && sessionId != "all") chatViewModel.switchSession(sessionId)
        }
        AppNavigationTarget.NewChat -> {
            navigateToAgent()
            requestNewChat()
        }
    }
}
