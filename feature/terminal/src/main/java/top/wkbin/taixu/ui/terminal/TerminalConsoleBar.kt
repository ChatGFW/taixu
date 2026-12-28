package top.wkbin.taixu.ui.terminal

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import top.wkbin.taixu.ui.miuix.HorizontalDivider
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.feature.terminal.R
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.SpotlightAnchor
import top.wkbin.taixu.ui.components.spotlightAnchor
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleSurface

/**
 * 终端顶栏：左返回/导航，中部展示当前会话切换胶囊，右侧快捷新建会话；
 * 底边微细分割线收口，终端底色直通状态栏。
 */
@Composable
internal fun TerminalConsoleBar(
    onBack: (() -> Unit)?,
    onOpenNavigation: (() -> Unit)?,
    onOpenSessions: () -> Unit,
    sessionsAnchor: SpotlightAnchor?,
    modifier: Modifier = Modifier,
    contentColor: Color = Color.White,
    sessionTitle: String? = null,
    sessionSubtitle: String? = null,
    sessionCount: Int = 0,
    onNewSession: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        when {
            onBack != null -> ConsoleIconButton(
                RuntimeIconName.Back,
                stringResource(R.string.terminal_back),
                onClick = onBack,
                tint = contentColor,
            )
            onOpenNavigation != null -> ConsoleIconButton(
                RuntimeIconName.Menu,
                stringResource(R.string.terminal_open_navigation),
                onClick = onOpenNavigation,
                tint = contentColor,
            )
            else -> Spacer(Modifier.size(36.dp))
        }

        if (!sessionTitle.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .widthIn(max = 240.dp)
                    .squircleSurface(contentColor.copy(alpha = 0.08f), 8.dp)
                    .clickable(onClick = onOpenSessions)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RuntimeIcon(RuntimeIconName.Terminal, Modifier.size(13.dp), contentColor.copy(alpha = 0.85f))
                Text(
                    text = buildString {
                        append(sessionTitle)
                        if (!sessionSubtitle.isNullOrBlank()) {
                            append(" · ")
                            append(sessionSubtitle)
                        }
                    },
                    style = RuntimeTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = contentColor.copy(alpha = 0.92f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (sessionCount > 1) {
                    Text(
                        text = "$sessionCount",
                        style = RuntimeTheme.typography.labelSmall,
                        color = contentColor,
                        modifier = Modifier
                            .squircleBackground(contentColor.copy(alpha = 0.16f), 4.dp)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
                RuntimeIcon(RuntimeIconName.ChevronDown, Modifier.size(12.dp), contentColor.copy(alpha = 0.65f))
            }
        } else {
            Spacer(Modifier.weight(1f))
        }

        ConsoleIconButton(
            RuntimeIconName.Plus,
            stringResource(R.string.terminal_sessions),
            onClick = onNewSession ?: onOpenSessions,
            modifier = sessionsAnchor?.let { Modifier.spotlightAnchor(it) } ?: Modifier,
            tint = contentColor,
        )
    }
    HorizontalDivider(thickness = 0.5.dp, color = contentColor.copy(alpha = 0.15f))
}

/** 顶栏小图标钮：36dp 触控面，顶栏总高停在 40dp 一线。 */
@Composable
private fun ConsoleIconButton(
    icon: RuntimeIconName,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Color.White,
) {
    RuntimeIconButton(
        onClick = onClick,
        contentDescription = contentDescription,
        modifier = modifier.size(36.dp),
    ) {
        RuntimeIcon(icon, Modifier.size(18.dp), tint)
    }
}
