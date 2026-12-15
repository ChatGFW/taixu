package top.wkbin.taixu.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import top.wkbin.taixu.ui.miuix.RuntimeTheme

/** 独立对话阅读字号（单位 sp，范围 10..28，默认 15sp）。 */
val LocalChatFontSizeSp = compositionLocalOf { 15 }

@Composable
fun ProvideChatFontSize(fontSizeSp: Int, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalChatFontSizeSp provides fontSizeSp.coerceIn(10, 28), content = content)
}

/**
 * 聊天阅读面字阶：相对全局 [RuntimeTheme.typography] 略小、行距更松、不加粗，
 * 让长回复更接近轻松对话密度（避免正文「又密又粗」）。
 */
@Immutable
data class ChatReadingTypography(
    val body: TextStyle,
    /** 输入框正文/占位，与气泡阅读面同级，避免比消息更大。 */
    val composer: TextStyle,
    val heading1: TextStyle,
    val heading2: TextStyle,
    val heading3: TextStyle,
    val heading4: TextStyle,
)

@Composable
fun chatReadingTypography(): ChatReadingTypography {
    val base = RuntimeTheme.typography
    val bodySp = LocalChatFontSizeSp.current.coerceIn(10, 28)
    return remember(base, bodySp) {
        val bodyLineHeightSp = (bodySp * 1.53f).roundToInt().coerceAtLeast(bodySp + 4)
        val composerLineHeightSp = (bodySp * 1.40f).roundToInt().coerceAtLeast(bodySp + 3)
        val body = base.bodyMedium.copy(
            fontSize = bodySp.sp,
            lineHeight = bodyLineHeightSp.sp,
            fontWeight = FontWeight.Normal,
            letterSpacing = 0.sp,
        )
        ChatReadingTypography(
            body = body,
            composer = body.copy(lineHeight = composerLineHeightSp.sp),
            heading1 = base.titleMedium.copy(
                fontSize = (bodySp + 2).sp,
                lineHeight = (bodyLineHeightSp + 1).sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.sp,
            ),
            heading2 = base.titleSmall.copy(
                fontSize = (bodySp + 1).sp,
                lineHeight = bodyLineHeightSp.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.sp,
            ),
            heading3 = base.titleSmall.copy(
                fontSize = bodySp.sp,
                lineHeight = (bodyLineHeightSp - 1).sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.sp,
            ),
            heading4 = base.bodyMedium.copy(
                fontSize = bodySp.sp,
                lineHeight = (bodyLineHeightSp - 1).sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.sp,
            ),
        )
    }
}
