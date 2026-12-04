package top.wkbin.taixu.ui.bot

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.database.repository.BotSecretRepository
import top.wkbin.taixu.core.model.ApprovalMode
import top.wkbin.taixu.core.model.McpServerConfig
import top.wkbin.taixu.core.model.bot.BotSecretMeta
import top.wkbin.taixu.feature.bot.R
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeFilledTonalButton
import top.wkbin.taixu.ui.components.RuntimeFilterChip
import top.wkbin.taixu.ui.components.RuntimeSwitch
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun BotPrivacyAndWorkspaceSection(
    isPrivate: Boolean,
    isMainBot: Boolean,
    workspacePath: String,
    approvalMode: String?,
    enabled: Boolean,
    onPrivateChange: (Boolean) -> Unit,
    onWorkspaceChange: (String) -> Unit,
    onApprovalModeChange: (String?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.fbot_privacy_title), style = RuntimeTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.fbot_privacy_desc),
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }
            RuntimeSwitch(
                checked = isPrivate,
                onCheckedChange = onPrivateChange,
                enabled = enabled && !isMainBot,
            )
        }
        RuntimeFilledTextField(
            value = workspacePath,
            onValueChange = { onWorkspaceChange(it.take(120)) },
            labelText = stringResource(R.string.fbot_workspace_label),
            placeholder = { Text(stringResource(R.string.fbot_workspace_placeholder)) },
            singleLine = true,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(stringResource(R.string.fbot_approval_preset_title), style = RuntimeTheme.typography.bodyMedium)
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val current = approvalMode ?: ApprovalMode.FULL_ACCESS.id
            listOf(
                ApprovalMode.FULL_ACCESS.id to R.string.fbot_approval_full,
                ApprovalMode.ASSISTED.id to R.string.fbot_approval_risky,
                ApprovalMode.REQUEST.id to R.string.fbot_approval_all,
            ).forEach { (id, labelRes) ->
                RuntimeFilterChip(
                    selected = current == id,
                    onClick = { onApprovalModeChange(if (id == ApprovalMode.FULL_ACCESS.id) null else id) },
                    enabled = enabled,
                    label = { Text(stringResource(labelRes)) },
                )
            }
        }
    }
}

@Composable
internal fun BotCatalogPacksSection(
    servers: List<McpServerConfig>,
    allowedServers: List<String>?,
    catalogServers: List<String>,
    enabled: Boolean,
    onChange: (List<String>) -> Unit,
) {
    val allowedLower = allowedServers?.map { it.lowercase() }?.toSet()
    val candidates = servers.filter {
        it.isEnabled && (allowedLower == null || it.id.lowercase() in allowedLower || it.name.lowercase() in allowedLower)
    }
    if (candidates.isEmpty()) return
    val catalogLower = catalogServers.map { it.lowercase() }.toSet()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.fbot_catalog_title), style = RuntimeTheme.typography.bodyMedium)
        Text(
            stringResource(R.string.fbot_catalog_desc),
            style = RuntimeTheme.typography.labelSmall,
            color = RuntimeTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            candidates.forEach { server ->
                val inCatalog = server.id.lowercase() in catalogLower
                RuntimeFilterChip(
                    selected = inCatalog,
                    onClick = {
                        val next = if (inCatalog) {
                            catalogServers.filterNot { it.equals(server.id, ignoreCase = true) }
                        } else {
                            catalogServers + server.id
                        }
                        onChange(next)
                    },
                    enabled = enabled,
                    label = { Text(server.name) },
                )
            }
        }
    }
}

@Composable
internal fun BotSecretsPanel(
    secrets: List<BotSecretMeta>,
    enabled: Boolean,
    onSaveSecret: (name: String, purpose: String, rawValue: String, onlyThisBot: Boolean) -> Unit,
    onDeleteSecret: (String) -> Unit,
) {
    var showAdd by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(stringResource(R.string.fbot_secrets_panel_title), style = RuntimeTheme.typography.bodyMedium, maxLines = 1)
                Text(
                    stringResource(R.string.fbot_secrets_panel_desc),
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
            }
            BotCompactPill(
                text = stringResource(R.string.fbot_secrets_add),
                enabled = enabled,
                onClick = { showAdd = true },
            )
        }
        secrets.forEach { meta ->
            Surface(
                color = RuntimeTheme.colorScheme.surfaceContainerLowest,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${BotSecretRepository.ENV_PREFIX}${meta.name}",
                            style = RuntimeTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            meta.purpose,
                            style = RuntimeTheme.typography.labelSmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    RuntimeTextButton(onClick = { onDeleteSecret(meta.name) }, enabled = enabled) {
                        Text(stringResource(R.string.fbot_delete))
                    }
                }
            }
        }
    }

    if (showAdd) {
        var name by remember { mutableStateOf("") }
        var purpose by remember { mutableStateOf("") }
        var rawValue by remember { mutableStateOf("") }
        var onlyThisBot by remember { mutableStateOf(true) }
        RuntimeAlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(stringResource(R.string.fbot_secrets_add)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    RuntimeFilledTextField(
                        value = name,
                        onValueChange = { name = it.uppercase().take(48) },
                        labelText = stringResource(R.string.fbot_secret_name_label),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    RuntimeFilledTextField(
                        value = purpose,
                        onValueChange = { purpose = it.take(160) },
                        labelText = stringResource(R.string.fbot_secret_purpose_label),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    RuntimeFilledTextField(
                        value = rawValue,
                        onValueChange = { rawValue = it },
                        labelText = stringResource(R.string.fbot_secret_value_label),
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(stringResource(R.string.fbot_secret_scope_private), style = RuntimeTheme.typography.bodySmall)
                        RuntimeSwitch(checked = onlyThisBot, onCheckedChange = { onlyThisBot = it })
                    }
                }
            },
            confirmButton = {
                RuntimeTextButton(
                    enabled = name.isNotBlank() && rawValue.trim().length >= 4,
                    onClick = {
                        onSaveSecret(name, purpose, rawValue, onlyThisBot)
                        showAdd = false
                    },
                ) {
                    Text(stringResource(R.string.fbot_secret_save))
                }
            },
            dismissButton = {
                RuntimeTextButton(onClick = { showAdd = false }) {
                    Text(stringResource(R.string.fbot_cancel))
                }
            },
        )
    }
}
