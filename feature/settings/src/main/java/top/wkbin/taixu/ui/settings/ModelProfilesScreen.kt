package top.wkbin.taixu.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.koin.compose.viewmodel.koinViewModel
import top.wkbin.taixu.core.database.AiModelEntity
import top.wkbin.taixu.core.model.ModelGroup
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconButton
import top.wkbin.taixu.ui.components.RuntimeIconMenu
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.RuntimeTopBar
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf
import top.wkbin.taixu.ui.components.runtimeScrollViewport
import top.wkbin.taixu.ui.miuix.ButtonDefaults
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Scaffold
import top.wkbin.taixu.ui.miuix.TopAppBarDefaults
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.Text

/** 模型档案与故障转移组管理独立页面 */
@Composable
fun ModelProfilesScreen(
    onBack: () -> Unit,
    onCreate: () -> Unit,
    onEdit: (String) -> Unit,
    onCreateGroup: () -> Unit = {},
    onEditGroup: (String) -> Unit = {},
    viewModel: SettingsViewModel? = previewOrNull { koinViewModel() },
    groupsViewModel: ModelGroupsViewModel? = previewOrNull { koinViewModel() },
) {
    val models by viewModel?.models?.collectAsStateWithLifecycle() ?: previewStateOf(emptyList())
    val groups by groupsViewModel?.groups?.collectAsStateWithLifecycle() ?: previewStateOf(emptyList())
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    var showingGroups by rememberSaveable { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var showExportAllDialog by remember { mutableStateOf(false) }
    var singleExportModel by remember { mutableStateOf<AiModelEntity?>(null) }
    var modelPendingDelete by remember { mutableStateOf<AiModelEntity?>(null) }
    var groupPendingDelete by remember { mutableStateOf<ModelGroup?>(null) }
    var importing by remember { mutableStateOf(false) }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        containerColor = RuntimeTheme.colorScheme.surface,
        topBar = {
            RuntimeTopBar(
                title = "模型档案",
                onBack = onBack,
                scrollBehavior = scrollBehavior,
                actions = {
                    RuntimeIconButton(
                        onClick = { if (showingGroups) onCreateGroup() else onCreate() },
                        contentDescription = if (showingGroups) "新建故障转移组" else "新增模型档案",
                    ) {
                        RuntimeIcon(RuntimeIconName.Plus, Modifier.size(20.dp))
                    }
                    RuntimeIconMenu(
                        entries = listOf(
                            DropdownEntry(
                                items = listOf(
                                    DropdownItem(
                                        text = "新建故障转移组",
                                        icon = { mod -> RuntimeIcon(RuntimeIconName.Hub, mod) },
                                        onClick = onCreateGroup,
                                    ),
                                    DropdownItem(
                                        text = "导入模型配置",
                                        icon = { mod -> RuntimeIcon(RuntimeIconName.Download, mod) },
                                        onClick = { showImportDialog = true },
                                    ),
                                    DropdownItem(
                                        text = "导出全部配置",
                                        icon = { mod -> RuntimeIcon(RuntimeIconName.OpenInNew, mod) },
                                        onClick = {
                                            if (models.isEmpty()) {
                                                Toast.makeText(context, "暂无模型档案可导出", Toast.LENGTH_SHORT).show()
                                            } else {
                                                showExportAllDialog = true
                                            }
                                        },
                                    ),
                                ),
                            ),
                        ),
                        modifier = Modifier.size(40.dp),
                    ) {
                        RuntimeIcon(RuntimeIconName.More, Modifier.size(20.dp))
                    }
                },
            )
        },
    ) { padding ->
        ModelProfilesContent(
            modifier = runtimeScrollViewport(padding),
            scaffoldPadding = padding,
            topBarScroll = scrollBehavior.nestedScrollConnection,
            models = models,
            onEdit = { model -> onEdit(model.id) },
            onActivate = { id -> viewModel?.setActiveModel(id) },
            onDelete = { model -> modelPendingDelete = model },
            onExportSingle = { model -> singleExportModel = model },
            groups = groups,
            showingGroups = showingGroups,
            onShowingGroupsChange = { showingGroups = it },
            onEditGroup = { group -> onEditGroup(group.id) },
            onActivateGroup = { id -> groupsViewModel?.activateGroup(id) },
            onDeleteGroup = { group -> groupPendingDelete = group },
        )
    }

    if (showImportDialog) {
        ModelImportDialog(
            onDismiss = { showImportDialog = false },
            importing = importing,
            models = models,
            parseProfiles = { raw -> viewModel?.parseProfilesFromJson(raw) ?: Result.failure(IllegalStateException()) },
            onImportJson = { jsonStr, mode ->
                if (importing) return@ModelImportDialog
                importing = true
                coroutineScope.launch {
                    val result = viewModel?.importProfilesFromJson(jsonStr, mode)
                    importing = false
                    result?.fold(
                        onSuccess = { count ->
                            Toast.makeText(context, "成功导入 $count 个模型档案", Toast.LENGTH_SHORT).show()
                            showImportDialog = false
                        },
                        onFailure = { _ ->
                            Toast.makeText(context, "导入失败：JSON 无法解析或配置无效，请检查后重试", Toast.LENGTH_LONG).show()
                        },
                    )
                }
            },
        )
    }

    if (showExportAllDialog) {
        val groupHint = if (groups.isNotEmpty()) "（含 ${groups.size} 个故障转移组）" else ""
        ModelExportDialog(
            title = "批量导出模型档案",
            subtitle = "准备导出 ${models.size} 个模型档案配置$groupHint",
            onDismiss = { showExportAllDialog = false },
            onGenerateJson = { includeKeys ->
                viewModel?.exportAllProfilesJson(includeKeys).orEmpty()
            },
        )
    }

    singleExportModel?.let { targetModel ->
        ModelExportDialog(
            title = "导出模型档案配置",
            subtitle = "模型: ${targetModel.name} (${targetModel.provider})",
            defaultFileName = "taixu_model_${targetModel.name.replace(" ", "_")}.json",
            onDismiss = { singleExportModel = null },
            onGenerateJson = { includeKeys ->
                viewModel?.exportSingleProfileJson(targetModel.id, includeKeys) ?: ""
            },
        )
    }

    modelPendingDelete?.let { target ->
        RuntimeAlertDialog(
            onDismissRequest = { modelPendingDelete = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuntimeIcon(RuntimeIconName.Alert, Modifier.size(20.dp), RuntimeTheme.colorScheme.error)
                    Text("删除模型档案")
                }
            },
            text = { Text("确定要删除模型档案「${target.name}」吗？此操作将同时清理该模型保存的 API Key 与模型组引用。") },
            confirmButton = {
                RuntimeTextButton(
                    onClick = {
                        viewModel?.deleteModel(target.id)
                        modelPendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RuntimeTheme.colorScheme.error,
                        contentColor = RuntimeTheme.colorScheme.onError,
                    ),
                ) {
                    Text("确认删除", color = RuntimeTheme.colorScheme.onError)
                }
            },
            dismissButton = { RuntimeTextButton(onClick = { modelPendingDelete = null }) { Text("取消") } },
        )
    }

    groupPendingDelete?.let { target ->
        RuntimeAlertDialog(
            onDismissRequest = { groupPendingDelete = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RuntimeIcon(RuntimeIconName.Alert, Modifier.size(20.dp), RuntimeTheme.colorScheme.error)
                    Text("删除故障转移组")
                }
            },
            text = { Text("确定要删除故障转移组「${target.name}」吗？组内引用的单模型档案本身不会被删除。") },
            confirmButton = {
                RuntimeTextButton(
                    onClick = {
                        groupsViewModel?.deleteGroup(target.id)
                        groupPendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = RuntimeTheme.colorScheme.error,
                        contentColor = RuntimeTheme.colorScheme.onError,
                    ),
                ) {
                    Text("确认删除", color = RuntimeTheme.colorScheme.onError)
                }
            },
            dismissButton = { RuntimeTextButton(onClick = { groupPendingDelete = null }) { Text("取消") } },
        )
    }
}
