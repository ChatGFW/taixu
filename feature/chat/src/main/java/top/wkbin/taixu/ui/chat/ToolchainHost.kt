package top.wkbin.taixu.ui.chat

import androidx.compose.runtime.setValue

import androidx.compose.runtime.getValue

import top.wkbin.taixu.ui.miuix.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import org.koin.compose.viewmodel.koinViewModel

/**
 * 沙箱工具链面板宿主。
 *
 * 红点逻辑：ToolchainViewModel.hasGap 在检测完成后主动更新，
 * 即便用户没打开面板，只要后台/入口触发了检测，红点也会亮起。
 */
@Composable
internal fun ToolchainHost(visible: Boolean, onDismiss: () -> Unit, onGapChanged: (Boolean) -> Unit) {
    if (visible) {
        ToolchainSheet(onDismiss = onDismiss, onGapChanged = onGapChanged)
    }
}

@Composable
internal fun ToolchainSheet(
    onDismiss: () -> Unit,
    onGapChanged: (Boolean) -> Unit,
) {
    val viewModel: ToolchainViewModel = koinViewModel()
    val hasGap by viewModel.hasGap.collectAsStateWithLifecycle()

    // 打开面板只在缓存过期时重测；用户点「重新检测」才会强制刷新
    LaunchedEffect(Unit) { viewModel.refresh(force = false) }
    LaunchedEffect(hasGap) { onGapChanged(hasGap) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Box(modifier = Modifier.padding(bottom = 24.dp)) {
            ToolchainPanel(viewModel = viewModel)
        }
    }
}
