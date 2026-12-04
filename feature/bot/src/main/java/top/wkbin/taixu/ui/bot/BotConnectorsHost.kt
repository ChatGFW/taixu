package top.wkbin.taixu.ui.bot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun rememberBrowserTakeoverState(
    takeoverBus: BotBrowserTakeoverBus = koinInject(),
): Pair<BrowserTakeoverUiState, BotBrowserTakeoverBus> {
    val state by takeoverBus.state.collectAsStateWithLifecycle()
    return state to takeoverBus
}

@Composable
internal fun BotConnectorsOverlayHost(
    showHub: Boolean,
    takeoverUrl: String?,
    targetBotId: String? = null,
    onDismissHub: () -> Unit,
    onOpenTakeoverUrl: (String) -> Unit,
    onDismissTakeover: () -> Unit,
    onOpenBotTemplates: (() -> Unit)? = null,
    onHandbackResume: ((String) -> Unit)? = null,
    takeoverBus: BotBrowserTakeoverBus = koinInject(),
    connectorController: BotConnectorController = koinInject(),
) {
    val takeoverState by takeoverBus.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    if (showHub) {
        BotConnectorsHubSheet(
            targetBotId = targetBotId,
            onDismiss = onDismissHub,
            onOpenWebUrl = { url -> onOpenTakeoverUrl(url) },
            onOpenBotTemplates = onOpenBotTemplates,
        )
    }

    if (takeoverUrl != null) {
        BotBrowserTakeoverSheet(
            initialUrl = takeoverUrl,
            takeoverBus = takeoverBus,
            state = takeoverState,
            onDismiss = onDismissTakeover,
            onOAuthCallback = { uri ->
                scope.launch {
                    connectorController.completeOAuthCallback(uri)
                    takeoverBus.releaseControlToBot()
                    onDismissTakeover()
                }
            },
            onHandbackAndResume = onHandbackResume,
        )
    }
}
