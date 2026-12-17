package top.wkbin.taixu.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.wkbin.taixu.harness.oauth.ProviderOAuthLoginState
import top.wkbin.taixu.harness.oauth.ProviderOAuthManager
import top.wkbin.taixu.harness.oauth.SubscriptionOAuthProvider
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

/**
 * Codex / Grok 订阅 OAuth 登录与账号模型同步面板（独立拆分以保护 ModelEditorScreen 行数上限）。
 * 纯 Miuix + Runtime 组件，禁用 Material 3。
 */
@Composable
internal fun ProviderOAuthSection(
    providerId: String,
    onModelsSynced: (List<String>) -> Unit,
) {
    val oauthProvider = SubscriptionOAuthProvider.fromProviderId(providerId) ?: return
    val manager = previewOrNull { koinInject<ProviderOAuthManager>() } ?: return
    val summaries by manager.summaries.collectAsStateWithLifecycle()
    val loginState by manager.loginState.collectAsStateWithLifecycle()
    val summary = summaries[oauthProvider]
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var syncing by remember { mutableStateOf(false) }
    var startingLogin by remember { mutableStateOf(false) }
    var loginJob by remember(providerId) { mutableStateOf<Job?>(null) }
    var statusMessage by remember(providerId) { mutableStateOf<String?>(null) }

    val activeAuth = (loginState as? ProviderOAuthLoginState.Authorizing)
        ?.takeIf { it.provider == oauthProvider }
    val loggingIn = startingLogin || activeAuth != null

    fun openSystemBrowser(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure {
                statusMessage = "未能自动调起浏览器，请手动复制或访问授权链接"
            }
    }

    RuntimeSectionTitle("${oauthProvider.displayName} 订阅账号")
    RuntimeCard(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (summary?.signedIn == true) {
                val identity = summary.email ?: summary.displayName ?: summary.accountId ?: "已连接"
                Text(
                    text = if (summary.needsReauth) "账号需要重新验证：$identity" else "已登录：$identity",
                    style = RuntimeTheme.typography.bodyMedium,
                    color = if (summary.needsReauth) RuntimeTheme.colorScheme.error else RuntimeTheme.colorScheme.onSurface,
                )
            } else {
                Text(
                    text = "使用浏览器登录订阅账号后即可直连，无需手工填写 API Key。",
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (activeAuth?.userCode != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "设备验证码：${activeAuth.userCode}",
                        style = RuntimeTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                        color = RuntimeTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    RuntimeOutlinedButton(
                        onClick = {
                            val cb = context.getSystemService(ClipboardManager::class.java)
                            cb?.setPrimaryClip(ClipData.newPlainText("device_code", activeAuth.userCode))
                            Toast.makeText(context, "已复制验证码", Toast.LENGTH_SHORT).show()
                        },
                    ) { Text("复制") }
                }
            }

            statusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }

            RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                RuntimeButton(
                    onClick = {
                        if (startingLogin || loggingIn || syncing) return@RuntimeButton
                        statusMessage = null
                        startingLogin = true
                        loginJob = scope.launch {
                            try {
                                runCatching {
                                    manager.login(oauthProvider) { url, userCode ->
                                        if (userCode != null) statusMessage = "请在浏览器输入验证码 $userCode 完成授权…"
                                        openSystemBrowser(url)
                                    }
                                }.onSuccess { acc ->
                                    statusMessage = "登录成功：${acc.email ?: acc.accountId ?: "已完成"}"
                                }.onFailure { err ->
                                    if (err is CancellationException) throw err
                                    statusMessage = err.message ?: "登录失败"
                                }
                            } catch (cancelled: CancellationException) {
                                statusMessage = "已取消 ${oauthProvider.displayName} 授权"
                                throw cancelled
                            } finally {
                                startingLogin = false
                                loginJob = null
                            }
                        }
                    },
                    enabled = !loggingIn && !syncing,
                ) {
                    if (loggingIn) {
                        RuntimeCircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("等待授权…")
                    } else {
                        Text(if (summary?.signedIn == true) "重新登录" else "浏览器登录")
                    }
                }

                if (loggingIn) {
                    if (activeAuth?.authorizationUrl != null) {
                        RuntimeOutlinedButton(
                            onClick = {
                                val cb = context.getSystemService(ClipboardManager::class.java)
                                cb?.setPrimaryClip(ClipData.newPlainText("oauth_url", activeAuth.authorizationUrl))
                                Toast.makeText(context, "已复制授权链接", Toast.LENGTH_SHORT).show()
                            },
                        ) { Text("复制授权链接") }
                    }
                    RuntimeOutlinedButton(
                        onClick = { loginJob?.cancel() },
                    ) { Text("取消授权") }
                }

                if (summary?.signedIn == true) {
                    RuntimeFilledTonalButton(
                        onClick = {
                            statusMessage = null
                            scope.launch {
                                syncing = true
                                runCatching { manager.syncModels(oauthProvider) }
                                    .onSuccess { synced ->
                                        if (synced.isNotEmpty()) {
                                            onModelsSynced(synced)
                                            statusMessage = "已同步 ${synced.size} 个订阅可用模型"
                                        } else {
                                            statusMessage = "账号模型目录返回为空"
                                        }
                                    }
                                    .onFailure { err ->
                                        if (err is CancellationException) throw err
                                        statusMessage = err.message ?: "同步模型失败"
                                    }
                                syncing = false
                            }
                        },
                        enabled = !loggingIn && !syncing,
                    ) {
                        if (syncing) {
                            RuntimeCircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            RuntimeIcon(RuntimeIconName.Download, Modifier.size(16.dp), RuntimeTheme.colorScheme.onSecondaryContainer)
                        }
                        Spacer(Modifier.width(6.dp))
                        Text("同步账号模型")
                    }

                    RuntimeOutlinedButton(
                        onClick = {
                            scope.launch {
                                manager.logout(oauthProvider)
                                statusMessage = "已退出 ${oauthProvider.displayName} 登录"
                            }
                        },
                        enabled = !loggingIn && !syncing,
                    ) { Text("退出登录") }
                }
            }
        }
    }
}
