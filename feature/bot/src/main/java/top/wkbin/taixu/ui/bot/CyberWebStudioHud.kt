package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun CyberWebTopHud(
    memberCount: Int,
    busyCount: Int,
    level: Int,
    boardCount: Int,
    darkCanvas: Boolean,
    onBackToChat: () -> Unit,
    onBoost: () -> Unit,
    onOpenAchievements: () -> Unit,
    onOpenBoard: () -> Unit,
    onToggleTheme: () -> Unit,
) {
    val hudBg = if (darkCanvas) Color(0xE6151E32) else Color(0xF0FFFFFF)
    val hudBorder = if (darkCanvas) Color(0x5538BDF8) else Color(0x66CBD5E1)
    val hudInk = if (darkCanvas) Color(0xFFF1F5F9) else Color(0xFF0F172A)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Surface(
            onClick = onBackToChat,
            shape = RoundedCornerShape(12.dp),
            color = hudBg,
            border = BorderStroke(1.dp, hudBorder),
            modifier = Modifier.size(34.dp).testTag("studio-back-to-chat-fab"),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                RuntimeIcon(RuntimeIconName.Back, Modifier.size(17.dp), tint = hudInk)
            }
        }
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = hudBg,
            border = BorderStroke(1.dp, hudBorder),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (busyCount > 0) Color(0xFF0284C7) else Color(0xFF10B981)),
                )
                Text(
                    text = if (busyCount > 0) "$busyCount 协同" else "$memberCount 在线",
                    style = RuntimeTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = hudInk,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        Box(Modifier.weight(1f))
        Surface(
            onClick = onBoost,
            shape = RoundedCornerShape(12.dp),
            color = hudBg,
            border = BorderStroke(1.dp, Color(0x66F59E0B)),
        ) {
            Text(
                text = "⚡提神",
                style = RuntimeTheme.typography.labelSmall,
                color = Color(0xFFD97706),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
        Surface(
            onClick = onOpenAchievements,
            shape = RoundedCornerShape(12.dp),
            color = hudBg,
            border = BorderStroke(1.dp, hudBorder),
        ) {
            Text(
                text = "Lv.$level",
                style = RuntimeTheme.typography.labelSmall,
                color = hudInk,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
        Surface(
            onClick = onOpenBoard,
            shape = RoundedCornerShape(12.dp),
            color = hudBg,
            border = BorderStroke(1.dp, hudBorder),
            modifier = Modifier.testTag("office-task-board"),
        ) {
            Text(
                text = "看板 $boardCount",
                style = RuntimeTheme.typography.labelSmall,
                color = Color(0xFF0284C7),
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
        Surface(
            onClick = onToggleTheme,
            shape = RoundedCornerShape(12.dp),
            color = hudBg,
            border = BorderStroke(1.dp, hudBorder),
        ) {
            Text(
                text = if (darkCanvas) "暗夜" else "极光",
                style = RuntimeTheme.typography.labelSmall,
                color = hudInk,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}
