package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.datastore.GuiSecretMeta
import top.wkbin.taixu.ui.components.RuntimeActionRow
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeFilledTextField
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.settings.LocalizedText as Text

/**
 * 零明文 GUI 凭据保险箱设置区块：
 * 用户在此预存登录密码/测试 Token，手机操作模型只见 `secret_id`，通过 `type_secret` 安全填入。
 */
@Composable
internal fun GuiSecretsSection(
    secrets: List<GuiSecretMeta>,
    onSaveSecret: (id: String, label: String, secret: String, onError: (String?) -> Unit) -> Unit,
    onDeleteSecret: (id: String) -> Unit,
) {
    var showAddDialog by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RuntimeSectionTitle(text = "零明文凭据保险箱（type_secret）")
        RuntimeCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    "预存测试账号密码或验证码密钥后，手机操作模型只能看到凭据 ID（如 login_pwd），执行时由本地直接安全填入，明文绝不上传给大模型或写入轨迹日志。",
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                if (secrets.isEmpty()) {
                    Text(
                        "当前尚未添加凭据。",
                        style = RuntimeTheme.typography.bodyMedium,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    secrets.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.id,
                                    style = RuntimeTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (item.label.isNotBlank()) {
                                    Text(
                                        text = item.label,
                                        style = RuntimeTheme.typography.bodySmall,
                                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            RuntimeTextButton(onClick = { onDeleteSecret(item.id) }) {
                                Text("删除")
                            }
                        }
                    }
                }
                RuntimeOutlinedButton(
                    onClick = { showAddDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("添加凭据")
                }
            }
        }
    }

    if (showAddDialog) {
        AddGuiSecretDialog(
            onDismiss = { showAddDialog = false },
            onConfirm = { id, label, secret, onError ->
                onSaveSecret(id, label, secret) { err ->
                    if (err == null) showAddDialog = false else onError(err)
                }
            },
        )
    }
}

@Composable
private fun AddGuiSecretDialog(
    onDismiss: () -> Unit,
    onConfirm: (id: String, label: String, secret: String, onError: (String) -> Unit) -> Unit,
) {
    var secretId by remember { mutableStateOf("") }
    var label by remember { mutableStateOf("") }
    var secretValue by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加 GUI 凭据") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RuntimeFilledTextField(
                    value = secretId,
                    onValueChange = { secretId = it; errorText = null },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = resolveLegacyString("凭据 ID（仅英文/数字/_/-）"),
                    placeholder = { Text("login_password") },
                    singleLine = true,
                )
                RuntimeFilledTextField(
                    value = label,
                    onValueChange = { label = it; errorText = null },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = resolveLegacyString("用途备注（模型可见，勿填密码）"),
                    placeholder = { Text("测试环境账号登录密码") },
                    singleLine = true,
                )
                RuntimeFilledTextField(
                    value = secretValue,
                    onValueChange = { secretValue = it; errorText = null },
                    modifier = Modifier.fillMaxWidth(),
                    labelText = resolveLegacyString("凭据密文内容（模型不可见）"),
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    singleLine = true,
                )
                errorText?.let { err ->
                    Text(
                        text = err,
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            RuntimeActionRow(modifier = Modifier.fillMaxWidth()) {
                RuntimeTextButton(onClick = onDismiss) { Text("取消") }
                RuntimeButton(
                    onClick = {
                        onConfirm(secretId, label, secretValue) { errorText = it }
                    },
                ) { Text("保存") }
            }
        },
    )
}
