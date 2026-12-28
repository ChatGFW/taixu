package top.wkbin.taixu.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.compose.koinInject
import top.wkbin.taixu.core.datastore.RemoteServerRepository
import top.wkbin.taixu.core.model.RemoteServer
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleSurface

/** 首页远程入口：有连接档案才展示，不切换本机主系统。 */
@Composable
internal fun HomeRemoteServersSection(onOpen: (serverId: String) -> Unit) {
    val remoteServers by koinInject<RemoteServerRepository>().servers.collectAsStateWithLifecycle()
    if (remoteServers.isNotEmpty()) {
        RemoteServersOverviewCard(servers = remoteServers, onOpen = onOpen)
    }
}

/** 首页远程服务器入口：打开独立概览，不切换本机主系统。 */
@Composable
private fun RemoteServersOverviewCard(
    servers: List<RemoteServer>,
    onOpen: (serverId: String) -> Unit,
) {
    RuntimeCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RuntimeTheme.shapes.extraLarge,
        containerColor = RuntimeTheme.colorScheme.surfaceContainer,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("远程服务器", style = RuntimeTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium))
            Text(
                "查看指标不切换本机主系统；也可在聊天侧边栏按服务器新建对话。",
                style = RuntimeTheme.typography.bodySmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
            servers.forEach { server ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleSurface(RuntimeTheme.colorScheme.surfaceContainerHigh, 12.dp)
                        .clickable { onOpen(server.id) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .squircleBackground(RuntimeTheme.colorScheme.primary.copy(alpha = 0.10f), 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        RuntimeIcon(RuntimeIconName.Server, Modifier.size(18.dp), RuntimeTheme.colorScheme.primary)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            server.name,
                            style = RuntimeTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                        Text(
                            "${server.username}@${server.host}:${server.port}",
                            style = RuntimeTheme.typography.bodySmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                    RuntimeIcon(RuntimeIconName.ChevronRight, Modifier.size(16.dp), RuntimeTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
