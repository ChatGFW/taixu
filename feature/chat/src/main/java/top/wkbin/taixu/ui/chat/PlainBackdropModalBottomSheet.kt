package top.wkbin.taixu.ui.chat

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import top.wkbin.taixu.ui.miuix.ModalBottomSheet
import top.wkbin.taixu.ui.miuix.SheetState
import top.wkbin.taixu.ui.miuix.rememberModalBottomSheetState

/**
 * 聊天页统一底栏抽屉：委托项目 miuix `ModalBottomSheet`（底层 GlassBottomSheet / WindowBottomSheet），
 * 默认跳过半展开态并继承 rc05 底部抽屉背景色阶。命名保留 PlainBackdrop 以兼容既有调用。
 */
@Composable
internal fun PlainBackdropModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    containerColor: Color = Color.Unspecified,
    title: String? = null,
    startAction: (@Composable () -> Unit)? = null,
    endAction: (@Composable () -> Unit)? = null,
    scrollState: ScrollState? = null,
    consumeHeaderPaddingInContent: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        containerColor = containerColor,
        title = title,
        startAction = startAction,
        endAction = endAction,
        scrollState = scrollState,
        consumeHeaderPaddingInContent = consumeHeaderPaddingInContent,
        content = content,
    )
}
