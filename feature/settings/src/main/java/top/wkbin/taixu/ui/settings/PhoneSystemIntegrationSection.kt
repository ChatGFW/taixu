package top.wkbin.taixu.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.runtime.notice.NoticeInboxCenter
import top.wkbin.taixu.ui.components.NoticeBanner
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.settings.LocalizedText as Text

@Composable
internal fun PhoneSystemIntegrationSection(
    noticeEnabled: Boolean,
    noticeGranted: Boolean,
    noticeStatus: String,
    silentAudioEnabled: Boolean,
    silentAudioStatus: String,
    onToggleNoticeInbox: (Boolean) -> Unit,
    onClearNoticeInbox: () -> Unit,
    onToggleSilentAudio: (Boolean) -> Unit,
) {
    val context = LocalContext.current

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RuntimeSectionTitle("通知读取与后台静音防断网")

        RuntimeCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
            ToggleRow(
                icon = RuntimeIconName.Chat,
                title = "系统通知收件箱（Agent 只读）",
                subtitle = noticeStatus,
                checked = noticeEnabled,
                change = onToggleNoticeInbox,
            )
        }

        if (noticeEnabled) {
            RuntimeCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (!noticeGranted) {
                        NoticeBanner(
                            text = "尚未授予系统「通知使用权」，智能体暂时无法接收外部通知。请前往系统设置授予权限。",
                            isError = true,
                        )
                    } else {
                        Text(
                            "仅在设备解锁时供只读查询近期通知；验证码、动态码、密码及常驻前台通知均在本地直接拦截，绝不进入收件箱。",
                            style = RuntimeTheme.typography.bodySmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                        RuntimeOutlinedButton(
                            onClick = {
                                if (!NoticeInboxCenter.openListenerSettings(context)) {
                                    Toast.makeText(context, "无法直接跳转系统设置，请在系统「通知使用权」中手动开启太墟", Toast.LENGTH_LONG).show()
                                }
                            },
                        ) {
                            Text(if (noticeGranted) "通知使用权设置" else "开启通知使用权")
                        }
                        RuntimeOutlinedButton(onClick = onClearNoticeInbox) {
                            Text("清空缓存通知")
                        }
                    }
                }
            }
        }

        RuntimeCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
            ToggleRow(
                icon = RuntimeIconName.Battery,
                title = "后台任务静音防断网保活",
                subtitle = silentAudioStatus,
                checked = silentAudioEnabled,
                change = onToggleSilentAudio,
            )
        }
    }
}
