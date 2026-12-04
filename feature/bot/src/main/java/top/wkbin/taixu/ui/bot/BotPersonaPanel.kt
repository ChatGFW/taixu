package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.model.bot.Bot
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeSwitch
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.miuix.RuntimeSpacing
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

/**
 * Bot 人格与模型基础面板（聚焦核心身份设定，能力与隐私拆分至独立 Tab）。
 */
@Composable
internal fun BotPersonaPanel(
    bot: Bot,
    busy: Boolean,
    profiles: List<AiModelEntity>,
    onSaveIdentity: (
        name: String,
        role: String,
        persona: String,
        modelId: String,
        modelVariant: String?,
        isMainBot: Boolean,
        avatarSeed: String,
        allowModelSelection: Boolean,
    ) -> Unit,
    contentPadding: PaddingValues = runtimeContentPadding(top = RuntimeSpacing.pageTop, bottom = RuntimeSpacing.pageBottom),
    header: (@Composable () -> Unit)? = null,
) {
    var name by rememberSaveable(bot.id) { mutableStateOf(bot.name) }
    var role by rememberSaveable(bot.id) { mutableStateOf(bot.role) }
    var persona by rememberSaveable(bot.id) { mutableStateOf(bot.systemPrompt) }
    var modelId by remember(bot.id) { mutableStateOf(bot.modelId.orEmpty()) }
    var modelVariant by remember(bot.id) { mutableStateOf(bot.modelVariant) }
    var allowModelSelection by remember(bot.id) { mutableStateOf(bot.allowModelSelection) }
    var isMain by remember(bot.id) { mutableStateOf(bot.isMainBot) }
    var avatarSeed by remember(bot.id) { mutableStateOf(bot.avatarSeed) }
    var avatarLoading by remember { mutableStateOf(false) }

    LaunchedEffect(bot.modelId, bot.modelVariant, bot.allowModelSelection, bot.isMainBot) {
        modelId = bot.modelId.orEmpty()
        modelVariant = bot.modelVariant
        allowModelSelection = bot.allowModelSelection
        isMain = bot.isMainBot
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(RuntimeSpacing.cardGap),
    ) {
        header?.invoke()

        RuntimeCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        bot.name,
                        style = RuntimeTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (bot.isMainBot) StatusBadge(stringResource(R.string.fbot_main_bot))
                    if (bot.isPrivate) StatusBadge(stringResource(R.string.fbot_private_badge))
                }
                Text(
                    profiles.firstOrNull { it.id == bot.modelId }?.let {
                        "${it.name} / ${bot.modelVariant ?: it.model.substringBefore(',')}"
                    } ?: bot.modelId ?: stringResource(R.string.fbot_model_default),
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BotAvatarEditor(
                    avatarSeed,
                    name.ifBlank { bot.name },
                    bot.colorHex,
                    !busy,
                    onChange = { avatarSeed = it },
                    onLoading = { avatarLoading = it },
                )
            }
        }

        RuntimeFilledTextField(
            value = name,
            onValueChange = { name = it.take(40) },
            labelText = stringResource(R.string.fbot_name),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        RuntimeFilledTextField(
            value = role,
            onValueChange = { role = it.take(40) },
            labelText = stringResource(R.string.fbot_role),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        RuntimeFilledTextField(
            value = persona,
            onValueChange = { persona = it },
            labelText = stringResource(R.string.fbot_persona),
            placeholder = { Text(stringResource(R.string.fbot_persona_placeholder)) },
            minLines = 6,
            maxLines = 14,
            modifier = Modifier.fillMaxWidth(),
        )

        RuntimeCard(modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                BotModelPicker(profiles, modelId.takeIf(String::isNotBlank), modelVariant, !busy) { id, concrete ->
                    modelId = id.orEmpty()
                    modelVariant = concrete
                }
                BotModelPolicySwitch(allowModelSelection, !busy) { allowModelSelection = it }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.fbot_main_switch), style = RuntimeTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.fbot_main_bot),
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    RuntimeSwitch(
                        checked = isMain,
                        onCheckedChange = { isMain = it },
                        enabled = !busy && !bot.isPrivate,
                    )
                }
            }
        }

        val hasChanges = name != bot.name ||
            role != bot.role ||
            persona != bot.systemPrompt ||
            modelId != bot.modelId.orEmpty() ||
            modelVariant != bot.modelVariant ||
            allowModelSelection != bot.allowModelSelection ||
            isMain != bot.isMainBot ||
            avatarSeed != bot.avatarSeed

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (hasChanges) {
                RuntimeOutlinedButton(
                    onClick = {
                        name = bot.name
                        role = bot.role
                        persona = bot.systemPrompt
                        modelId = bot.modelId.orEmpty()
                        modelVariant = bot.modelVariant
                        allowModelSelection = bot.allowModelSelection
                        isMain = bot.isMainBot
                        avatarSeed = bot.avatarSeed
                    },
                    enabled = !busy,
                    modifier = Modifier.weight(0.42f),
                ) {
                    Text(stringResource(R.string.fbot_cancel))
                }
            }
            RuntimeButton(
                onClick = {
                    onSaveIdentity(name, role, persona, modelId, modelVariant, isMain, avatarSeed, allowModelSelection)
                },
                enabled = hasChanges && !busy && !avatarLoading && name.isNotBlank() && role.isNotBlank() && persona.isNotBlank(),
                modifier = Modifier.weight(1f),
            ) {
                Text(if (hasChanges) stringResource(R.string.fbot_save) else "已同步")
            }
        }
    }
}

/**
 * 能力白名单切换（纯函数，供测试）：
 * - 不限制（null）下首次点选 → 仅该服务；
 * - 已选中集合内切换选中/取消；
 * - 取消到空 → 回退 null（不限制），避免空集合把 MCP 全拒锁死。
 */
internal fun toggleCapabilitySelection(selected: List<String>?, serverId: String): List<String>? {
    val lower = serverId.lowercase()
    val current = selected ?: return listOf(serverId)
    val next = current.filterNot { it.lowercase() == lower }
    return if (next.size == current.size) current + serverId else next.ifEmpty { null }
}
