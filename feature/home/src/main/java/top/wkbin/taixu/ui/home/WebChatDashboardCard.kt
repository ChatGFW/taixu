package top.wkbin.taixu.ui.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleSurface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.wkbin.taixu.feature.home.R
import top.wkbin.taixu.ui.components.IconTile
import top.wkbin.taixu.ui.components.RuntimeButton as Button
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSwitch
import top.wkbin.taixu.runtime.webchat.WebChatServerStatus
import top.wkbin.taixu.runtime.remote.LocalNetworkAccess
import top.wkbin.taixu.runtime.remote.needsLocalNetworkPermission

/** WebChat 电脑大屏协作卡片 (Dashboard Bridge Card) */
@Composable
internal fun WebChatDashboardCard(
    status: WebChatServerStatus,
    onToggle: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val currentOnToggle by rememberUpdatedState(onToggle)
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) currentOnToggle(true)
        else Toast.makeText(context, R.string.home_webchat_permission_required, Toast.LENGTH_LONG).show()
    }
    val directUrl = "${status.accessUrl}?token=${status.pinCode}"

    RuntimeCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RuntimeTheme.shapes.extraLarge,
        containerColor = RuntimeTheme.colorScheme.surfaceContainer,
        contentPadding = PaddingValues(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    IconTile(
                        icon = RuntimeIconName.Globe,
                        size = 38.dp,
                        color = if (status.isRunning) RuntimeTheme.colorScheme.primary else RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.home_webchat_title),
                            style = RuntimeTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                            color = RuntimeTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = if (status.isRunning) stringResource(R.string.home_webchat_running)
                            else stringResource(R.string.home_webchat_hint, status.activeConnections),
                            style = RuntimeTheme.typography.bodySmall,
                            color = if (status.isRunning) RuntimeTheme.colorScheme.primary else RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                RuntimeSwitch(
                    checked = status.isRunning,
                    onCheckedChange = { enabled ->
                        if (enabled && context.needsLocalNetworkPermission()) {
                            permissionLauncher.launch(LocalNetworkAccess.PERMISSION)
                        } else currentOnToggle(enabled)
                    },
                )
            }

            AnimatedVisibility(
                visible = status.isRunning,
                enter = expandVertically(RuntimeTheme.motionScheme.defaultSpatialSpec()) + fadeIn(),
                exit = shrinkVertically(RuntimeTheme.motionScheme.defaultSpatialSpec()) + fadeOut(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleBackground(RuntimeTheme.colorScheme.surfaceContainerHigh, 12.dp)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.home_webchat_url_label),
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = status.accessUrl,
                                style = RuntimeTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = RuntimeTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .squircleSurface(RuntimeTheme.colorScheme.primaryContainer, 8.dp)
                                .clickable {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("WebChat Direct URL", directUrl))
                                    Toast.makeText(context, context.getString(R.string.home_webchat_copied), Toast.LENGTH_SHORT).show()
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            RuntimeIcon(RuntimeIconName.Copy, Modifier.size(14.dp), RuntimeTheme.colorScheme.primary)
                            Text(
                                stringResource(R.string.home_webchat_copy),
                                style = RuntimeTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                                color = RuntimeTheme.colorScheme.primary,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.home_webchat_pin_label),
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = status.pinCode,
                                style = RuntimeTheme.typography.titleMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                    letterSpacing = 2.sp,
                                ),
                                color = RuntimeTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            text = stringResource(R.string.home_webchat_hint, status.activeConnections),
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
