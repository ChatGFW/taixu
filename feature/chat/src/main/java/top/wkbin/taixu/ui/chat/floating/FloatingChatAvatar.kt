package top.wkbin.taixu.ui.chat.floating

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Calendar
import org.koin.compose.koinInject
import top.wkbin.taixu.core.datastore.XuanCatConfig
import top.wkbin.taixu.core.datastore.XuanCatPreferences
import top.wkbin.taixu.core.model.XuanCatMood
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.TaiXuXuanCat
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf
import top.wkbin.taixu.ui.miuix.RuntimeTheme

/** 悬浮对话胶囊/贴边把手的头像：默认小玄猫（随运行/思考/夜间切换情绪），可在设置关闭回退旧图标。 */
@Composable
internal fun FloatingChatAvatar(
    running: Boolean,
    thinkingLive: Boolean,
    size: Dp,
) {
    val prefs = previewOrNull { koinInject<XuanCatPreferences>() }
    val config by prefs?.config?.collectAsStateWithLifecycle(XuanCatConfig())
        ?: previewStateOf(XuanCatConfig())
    if (config.floatingChatAvatar) {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val mood = when {
            thinkingLive -> XuanCatMood.THINKING
            running -> XuanCatMood.WORKING
            hour in 0..5 -> XuanCatMood.SLEEPING
            else -> XuanCatMood.IDLE
        }
        TaiXuXuanCat(mood = mood, size = size + 8.dp)
    } else if (running) {
        RuntimeCircularProgressIndicator(
            modifier = Modifier.size(size),
            strokeWidth = 1.8.dp,
            color = RuntimeTheme.colorScheme.primary,
        )
    } else {
        RuntimeIcon(RuntimeIconName.Brain, modifier = Modifier.size(size), tint = RuntimeTheme.colorScheme.onSurface)
    }
}
