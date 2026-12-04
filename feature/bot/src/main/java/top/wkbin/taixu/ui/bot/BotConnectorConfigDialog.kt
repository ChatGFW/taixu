package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSwitch
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground

@Composable
internal fun BotConnectorConfigDialog(
    status: BotConnectorLiveStatus,
    hasTargetBot: Boolean,
    oauthError: String? = null,
    onDismiss: () -> Unit,
    onOpenWebLogin: (String) -> Unit,
    onClearWebCookie: () -> Unit,
    onStartOAuth: (customMcpUrl: String) -> Unit,
    onSaveApiConnection: (token: String, customMcpUrl: String, onlyThisBot: Boolean) -> Unit,
    onDisconnect: () -> Unit,
) {
    val spec = status.spec
    var token by remember(spec.id) { mutableStateOf("") }
    var mcpUrl by remember(spec.id) { mutableStateOf(spec.defaultMcpUrl) }
    var onlyThisBot by remember(spec.id) { mutableStateOf(false) }

    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = spec.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (status.isConnected) StatusBadge("已连接")
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = spec.summary,
                    style = RuntimeTheme.typography.labelMedium,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )

                // 方式一：网页账号登录授权
                if (spec.webLoginUrl != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .squircleBackground(
                                RuntimeTheme.colorScheme.surfaceContainerLow,
                                cornerRadius = 12.dp,
                            )
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("网页账号授权", style = RuntimeTheme.typography.titleSmall, maxLines = 1)
                            if (status.webLoggedIn) StatusBadge("网页已登录")
                        }
                        Text(
                            text = "在内置浏览器登录账号（支持扫码与二次验证），Bot 即可共享登录态。",
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                        BotSheetActionButton(
                            text = if (status.webLoggedIn) "查看或切换网页账号" else "打开内置浏览器登录",
                            leadingIcon = RuntimeIconName.Globe,
                            primary = true,
                            onClick = {
                                onOpenWebLogin(spec.webLoginUrl)
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (status.webLoggedIn) {
                            Text(
                                text = "清除该站点登录 Cookie",
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.error,
                                modifier = Modifier
                                    .align(Alignment.End)
                                    .clickable {
                                        onClearWebCookie()
                                        onDismiss()
                                    }
                                    .padding(vertical = 2.dp),
                            )
                        }
                    }
                }

                // 方式二：MCP OAuth / API 令牌接入
                if (spec.secretEnvKey != null || spec.defaultMcpUrl.isNotBlank()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .squircleBackground(
                                RuntimeTheme.colorScheme.surfaceContainerLow,
                                cornerRadius = 12.dp,
                            )
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("MCP / API 令牌接入", style = RuntimeTheme.typography.titleSmall, maxLines = 1)
                            when {
                                status.oauthAuthorized -> StatusBadge("OAuth 已授权")
                                status.secretConfigured || status.mcpEnabled -> StatusBadge("令牌已配置")
                            }
                        }
                        RuntimeFilledTextField(
                            value = mcpUrl,
                            onValueChange = { mcpUrl = it },
                            labelText = "远程 MCP 地址（可选）",
                            placeholder = { Text("https://mcp.notion.com/mcp") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (mcpUrl.trim().startsWith("https://")) {
                            BotSheetActionButton(
                                text = "OAuth 2.0 一键授权",
                                primary = false,
                                onClick = { onStartOAuth(mcpUrl) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (!oauthError.isNullOrBlank()) {
                            Text(
                                text = oauthError,
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.error,
                            )
                        }
                        if (spec.secretEnvKey != null) {
                            RuntimeFilledTextField(
                                value = token,
                                onValueChange = { token = it },
                                labelText = spec.tokenLabel,
                                placeholder = {
                                    Text(
                                        if (status.secretConfigured) "已加密保存（输入新值覆盖）"
                                        else "粘贴 ${spec.secretEnvKey}…",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (hasTargetBot) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("仅当前 Bot 私享", style = RuntimeTheme.typography.bodySmall, maxLines = 1)
                                    RuntimeSwitch(checked = onlyThisBot, onCheckedChange = { onlyThisBot = it })
                                }
                            }
                        }
                        BotSheetActionButton(
                            text = "保存令牌并启用",
                            enabled = token.isNotBlank() || mcpUrl.isNotBlank(),
                            primary = spec.webLoginUrl == null,
                            onClick = {
                                onSaveApiConnection(token, mcpUrl, onlyThisBot)
                                onDismiss()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (status.secretConfigured || status.mcpEnabled || status.oauthAuthorized) {
                    Text(
                        text = "断开连接并清除 API/OAuth 凭据",
                        style = RuntimeTheme.typography.labelSmall,
                        color = RuntimeTheme.colorScheme.error,
                        modifier = Modifier
                            .align(Alignment.End)
                            .clickable {
                                onDisconnect()
                                onDismiss()
                            }
                            .padding(vertical = 2.dp),
                    )
                }
            }
        },
        confirmButton = {
            RuntimeTextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}
