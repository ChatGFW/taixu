package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.components.RuntimeSwitch
import top.wkbin.taixu.ui.components.RuntimeWidthClass
import top.wkbin.taixu.ui.components.widthClassOf
import top.wkbin.taixu.ui.miuix.ModalBottomSheet
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.rememberModalBottomSheetState
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleSurface

@Composable
internal fun BotConnectorsHubSheet(
    targetBotId: String? = null,
    onDismiss: () -> Unit,
    onOpenWebUrl: (String) -> Unit,
    onOpenBotTemplates: (() -> Unit)? = null,
    controller: BotConnectorController = koinInject(),
) {
    val snapshot by remember(controller, targetBotId) {
        controller.observeHubSnapshot(targetBotId)
    }.collectAsStateWithLifecycle(initialValue = BotConnectorsHubSnapshot())

    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    var query by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf<String?>(null) }
    var editingItem by remember { mutableStateOf<BotConnectorLiveStatus?>(null) }
    var oauthError by remember { mutableStateOf<String?>(null) }

    val term = query.trim()
    val filteredItems = remember(snapshot.items, term, selectedCategory) {
        snapshot.items.filter { item ->
            (selectedCategory == null || item.spec.category.name == selectedCategory) &&
                (term.isEmpty() ||
                    item.spec.name.contains(term, ignoreCase = true) ||
                    item.spec.summary.contains(term, ignoreCase = true))
        }
    }
    val connectedCount = remember(snapshot.items) { snapshot.items.count { it.isConnected } }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        title = if (connectedCount > 0) "连接器与技能（已连 $connectedCount）" else "连接器与技能中心",
        scrollState = scrollState,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            val useTwoColumns = widthClassOf(maxWidth.value) != RuntimeWidthClass.Compact

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BotSearchField(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = "搜索应用、网页授权或技能…",
                        modifier = Modifier.weight(1f),
                    )
                    if (onOpenBotTemplates != null) {
                        BotCompactPill(
                            text = "Bot 市场",
                            onClick = {
                                onDismiss()
                                onOpenBotTemplates()
                            },
                        )
                    }
                }

                // 人工接管浏览器快捷控制台
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleSurface(
                            RuntimeTheme.colorScheme.primary.copy(alpha = 0.08f),
                            cornerRadius = 13.dp,
                        )
                        .clickable { onOpenWebUrl(snapshot.takeover.activeUrl) }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RuntimeIcon(
                        RuntimeIconName.Globe,
                        Modifier.size(19.dp),
                        tint = RuntimeTheme.colorScheme.primary,
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = if (snapshot.takeover.humanInControl) {
                                "🖐️ 人工接管中 · 共浏览已暂停"
                            } else {
                                "内置浏览器共浏览与人工接管"
                            },
                            style = RuntimeTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "遇到扫码、验证码或支付确认时可随时接手操作",
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BotCompactPill(
                        text = "打开网页",
                        primary = snapshot.takeover.humanInControl,
                        onClick = { onOpenWebUrl(snapshot.takeover.activeUrl) },
                    )
                }

                // 后台无人值守安全门禁
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .squircleBackground(
                            RuntimeTheme.colorScheme.surfaceContainerLow,
                            cornerRadius = 12.dp,
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f).padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text("无人值守域名安全锁", style = RuntimeTheme.typography.labelLarge, maxLines = 1)
                        Text(
                            "禁止定时任务在后台擅自打开新站点",
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    RuntimeSwitch(
                        checked = snapshot.blockUnattendedNav,
                        onCheckedChange = { controller.setBlockUnattendedNav(it) },
                    )
                }

                // 分类筛选胶囊
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    RuntimeFilterChip(
                        selected = selectedCategory == null,
                        onClick = { selectedCategory = null },
                        label = { Text("全部") },
                    )
                    BotConnectorCategory.entries.forEach { cat ->
                        RuntimeFilterChip(
                            selected = selectedCategory == cat.name,
                            onClick = { selectedCategory = cat.name },
                            label = { Text(cat.title) },
                        )
                    }
                    RuntimeFilterChip(
                        selected = selectedCategory == "PHONE_SKILLS",
                        onClick = { selectedCategory = "PHONE_SKILLS" },
                        label = { Text("手机技能 (${snapshot.phoneSkills.size})") },
                    )
                }

                // 应用连接器列表（窄屏手机单列完整展示不截断，宽屏平板双列排布）
                if (selectedCategory != "PHONE_SKILLS") {
                    val grouped = remember(filteredItems) { filteredItems.groupBy { it.spec.category } }
                    BotConnectorCategory.entries.forEach { cat ->
                        val sectionList = grouped[cat].orEmpty()
                        if (sectionList.isNotEmpty()) {
                            RuntimeSectionTitle(cat.title)
                            if (useTwoColumns) {
                                sectionList.chunked(2).forEach { pair ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        pair.forEach { item ->
                                            ConnectorGridTile(
                                                item = item,
                                                onClick = { editingItem = item },
                                                modifier = Modifier.weight(1f),
                                            )
                                        }
                                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                            } else {
                                sectionList.forEach { item ->
                                    ConnectorGridTile(
                                        item = item,
                                        onClick = { editingItem = item },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }

                if (selectedCategory == null || selectedCategory == "PHONE_SKILLS") {
                    RuntimeSectionTitle("本机应用操控技能")
                    if (snapshot.phoneSkills.isEmpty()) {
                        top.wkbin.taixu.ui.components.RuntimeSheetCard(
                            contentPadding = PaddingValues(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Bot 在虚拟屏完成至少 3 步手机 App 操作后会自动沉淀技能草稿；遇到密码与支付页自动停下交还人工。",
                                style = RuntimeTheme.typography.labelSmall,
                                color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        snapshot.phoneSkills.forEach { skill ->
                            PhoneSkillRowCard(
                                skill = skill,
                                onAccept = { controller.acceptPhoneSkill(skill.name) },
                                onDisable = { controller.disablePhoneSkill(skill.name) },
                            )
                        }
                    }
                }
            }
        }
    }

    editingItem?.let { current ->
        BotConnectorConfigDialog(
            status = current,
            hasTargetBot = targetBotId != null,
            oauthError = oauthError,
            onDismiss = {
                editingItem = null
                oauthError = null
            },
            onOpenWebLogin = { url ->
                scope.launch { controller.authorizeBrowserForBot(targetBotId) }
                onDismiss()
                onOpenWebUrl(url)
            },
            onClearWebCookie = {
                controller.clearConnectorWebCookies(current.spec)
            },
            onStartOAuth = { mcpUrl ->
                oauthError = null
                scope.launch {
                    controller.beginMcpOAuth(current.spec, mcpUrl, targetBotId)
                        .onSuccess { authUrl ->
                            editingItem = null
                            onDismiss()
                            onOpenWebUrl(authUrl)
                        }
                        .onFailure { err ->
                            oauthError = err.message ?: "该端点不支持自动 OAuth 发现，请改用静态令牌或网页登录"
                        }
                }
            },
            onSaveApiConnection = { token, mcpUrl, onlyThisBot ->
                scope.launch {
                    controller.connectApiOrMcp(current.spec, token, mcpUrl, targetBotId, onlyThisBot)
                }
            },
            onDisconnect = {
                scope.launch { controller.disconnect(current.spec) }
            },
        )
    }
}
