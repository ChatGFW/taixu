package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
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
import top.wkbin.taixu.core.model.bot.BotAvatarState
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text

/** 赛博指挥舱左上角悬浮 HUD：实时团队算力脉冲、一键聚焦忙碌成员、团队充能与氛围主题切换。 */
@Composable
internal fun CyberStudioHud(
    actors: List<OfficeActor>,
    atmosphere: CyberStudioAtmosphere,
    palette: CyberStudioPalette,
    teamXp: Int = 0,
    level: Int = 1,
    unlockedCount: Int = 0,
    onCycleAtmosphere: () -> Unit,
    onFocusNextActive: () -> Unit,
    onBoostTeam: () -> Unit = {},
    onOpenAchievements: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val busyCount = actors.count {
        it.state == BotAvatarState.EXECUTING || it.state == BotAvatarState.THINKING || it.state == BotAvatarState.ACTIVE
    }
    val waitingCount = actors.count {
        it.waitSeconds != null || it.needsSecret || it.state == BotAvatarState.BLOCKED || it.state == BotAvatarState.FAILED
    }
    val statusDotColor = when {
        waitingCount > 0 -> palette.accentWarm
        busyCount > 0 -> palette.accentPrimary
        else -> palette.accentSuccess.copy(alpha = 0.7f)
    }
    val statusLabel = when {
        waitingCount > 0 && busyCount > 0 -> "$busyCount 运行 · $waitingCount 待处理"
        waitingCount > 0 -> "$waitingCount 待处理"
        busyCount > 0 -> "$busyCount 协同中"
        actors.isEmpty() -> "指挥舱待命"
        else -> "${actors.size} 在岗待命"
    }

    Row(
        modifier = modifier
            .statusBarsPadding()
            .padding(top = 8.dp, start = 62.dp)
            .testTag("cyber-studio-hud"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .clickable(enabled = actors.isNotEmpty(), onClick = onFocusNextActive),
            shape = RoundedCornerShape(14.dp),
            color = palette.hudSurface,
            border = BorderStroke(1.dp, palette.deckBorder),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusDotColor),
                )
                Text(
                    text = statusLabel,
                    style = RuntimeTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = palette.hudText,
                )
            }
        }

        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onCycleAtmosphere)
                .testTag("cyber-studio-atmosphere"),
            shape = RoundedCornerShape(14.dp),
            color = palette.hudSurface,
            border = BorderStroke(1.dp, palette.accentSecondary.copy(alpha = 0.45f)),
        ) {
            Text(
                text = atmosphere.label,
                style = RuntimeTheme.typography.labelSmall,
                color = palette.accentPrimary,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }

        if (actors.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onBoostTeam)
                    .testTag("cyber-studio-boost"),
                shape = RoundedCornerShape(14.dp),
                color = palette.hudSurface,
                border = BorderStroke(1.dp, palette.accentWarm.copy(alpha = 0.55f)),
            ) {
                Text(
                    text = "☕ 全员提神",
                    style = RuntimeTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = palette.accentWarm,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .clickable(onClick = onOpenAchievements)
                .testTag("cyber-studio-achievements"),
            shape = RoundedCornerShape(14.dp),
            color = palette.hudSurface,
            border = BorderStroke(1.dp, palette.accentPrimary.copy(alpha = 0.45f)),
        ) {
            Text(
                text = "🏆 Lv.$level · $unlockedCount/${CyberAchievement.entries.size}",
                style = RuntimeTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = palette.hudText,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}
