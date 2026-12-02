package top.wkbin.taixu.ui.settings

import android.util.Log
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import top.wkbin.taixu.core.common.result.AppResult
import top.wkbin.taixu.core.datastore.StorageMaintenancePreferences
import top.wkbin.taixu.core.model.WorkspaceCleanupTier
import top.wkbin.taixu.core.model.WorkspaceDeletionMode
import top.wkbin.taixu.runtime.StorageCategory
import top.wkbin.taixu.runtime.StorageEntry
import top.wkbin.taixu.runtime.StorageManager
import top.wkbin.taixu.runtime.StorageRiskLevel
import top.wkbin.taixu.runtime.StorageUsage
import top.wkbin.taixu.runtime.cleanup.StorageMaintenanceScheduler
import top.wkbin.taixu.runtime.cleanup.WorkspaceCleanupEngine

enum class StorageViewMode(val label: String) { OVERVIEW("概览"), TREEMAP("树图"), SUNBURST("环图"), INSIGHTS("分析") }

enum class StorageFilter(val label: String) {
    ALL("全部"),
    RECLAIMABLE("可清理"),
    CAUTION("需谨慎"),
    PROTECTED("受保护"),
}

enum class StorageSort(val label: String) { SIZE("按大小"), RECLAIMABLE("按可释放"), FILES("按文件数") }

sealed interface CleanupDialogTarget {
    data object QuickSafe : CleanupDialogTarget
    data object AllProjectBuilds : CleanupDialogTarget
    data object DependencyCaches : CleanupDialogTarget
    data class CategoryTarget(val category: StorageCategory) : CleanupDialogTarget
    data class EntryTarget(val categoryId: String, val entry: StorageEntry) : CleanupDialogTarget
}

@Immutable
data class StorageUsageUiState(
    val usage: StorageUsage? = null,
    val refreshing: Boolean = false,
    val cleaningAction: String? = null,
    val message: String? = null,
    val messageIsError: Boolean = false,
    val viewMode: StorageViewMode = StorageViewMode.OVERVIEW,
    val activeFilter: StorageFilter = StorageFilter.ALL,
    val sort: StorageSort = StorageSort.SIZE,
    val expandedCategories: Set<String> = emptySet(),
    val focusCategoryId: String? = null,
    val dialogTarget: CleanupDialogTarget? = null,
    val workspaceCleanup: WorkspaceCleanupUiState = WorkspaceCleanupUiState(),
    val autoMaintenance: StorageAutoMaintenanceUiState = StorageAutoMaintenanceUiState(),
) {
    /** 按条目粒度筛选；分类只保留仍有匹配条目的项，并按当前排序方式排列。 */
    val filteredCategories: List<StorageCategory>
        get() = usage?.categories.orEmpty().mapNotNull { category ->
            val entries = category.entries.filter { it.bytes > 0 && matches(it) }.sortedWith(entryOrder())
            if (entries.isEmpty()) null else category.copy(entries = entries)
        }.sortedWith(categoryOrder())

    /** 依赖下载缓存的可释放量：谨慎级别中扣除项目缓存。 */
    val dependencyCleanableBytes: Long
        get() = usage?.let { (it.cautionCleanableBytes - it.projectCleanableBytes).coerceAtLeast(0L) } ?: 0L

    private fun matches(entry: StorageEntry): Boolean = when (activeFilter) {
        StorageFilter.ALL -> true
        StorageFilter.RECLAIMABLE -> entry.cleanable
        StorageFilter.CAUTION -> entry.riskLevel == StorageRiskLevel.CAUTION || entry.riskLevel == StorageRiskLevel.DANGEROUS
        StorageFilter.PROTECTED -> !entry.cleanable
    }

    private fun entryOrder(): Comparator<StorageEntry> = when (sort) {
        StorageSort.SIZE -> compareByDescending { it.bytes }
        StorageSort.RECLAIMABLE -> compareByDescending<StorageEntry> { it.reclaimableBytes }.thenByDescending { it.bytes }
        StorageSort.FILES -> compareByDescending { it.fileCount }
    }

    private fun categoryOrder(): Comparator<StorageCategory> = when (sort) {
        StorageSort.SIZE -> compareByDescending { c -> c.entries.sumOf { it.bytes } }
        StorageSort.RECLAIMABLE -> compareByDescending<StorageCategory> { it.reclaimableBytes }.thenByDescending { it.bytes }
        StorageSort.FILES -> compareByDescending { c -> c.entries.sumOf { it.fileCount } }
    }
}

class StorageUsageViewModel(
    private val storageManager: StorageManager,
    private val workspaceCleanupEngine: WorkspaceCleanupEngine? = null,
    private val workspaceNamesProvider: () -> List<String> = { listOf("default") },
    private val maintenancePreferences: StorageMaintenancePreferences? = null,
    private val maintenanceScheduler: StorageMaintenanceScheduler? = null,
) : ViewModel() {
    private val _uiState = MutableStateFlow(StorageUsageUiState())
    val uiState: StateFlow<StorageUsageUiState> = _uiState.asStateFlow()

    init {
        observeAutoMaintenance()
        refresh()
    }

    private fun observeAutoMaintenance() {
        val prefs = maintenancePreferences ?: return
        viewModelScope.launch {
            combine(prefs.autoCleanupEnabled, prefs.onlyCharging, prefs.lastRunSummary) { enabled, charging, summary ->
                StorageAutoMaintenanceUiState(enabled, charging, summary)
            }.collect { auto ->
                _uiState.update { it.copy(autoMaintenance = auto) }
            }
        }
    }

    fun setAutoCleanupEnabled(enabled: Boolean) {
        val prefs = maintenancePreferences ?: return
        viewModelScope.launch {
            prefs.setAutoCleanupEnabled(enabled)
            val charging = prefs.onlyCharging.first()
            maintenanceScheduler?.syncSchedule(enabled, charging)
        }
    }

    fun setAutoCleanupOnlyCharging(onlyCharging: Boolean) {
        val prefs = maintenancePreferences ?: return
        viewModelScope.launch {
            prefs.setOnlyCharging(onlyCharging)
            val enabled = prefs.autoCleanupEnabled.first()
            if (enabled) maintenanceScheduler?.syncSchedule(true, onlyCharging)
        }
    }

    fun setViewMode(mode: StorageViewMode) = _uiState.update { it.copy(viewMode = mode) }
    fun setFilter(filter: StorageFilter) = _uiState.update { it.copy(activeFilter = filter) }
    fun setSort(sort: StorageSort) = _uiState.update { it.copy(sort = sort) }
    fun focusCategory(categoryId: String?) = _uiState.update { it.copy(focusCategoryId = categoryId) }
    fun toggleCategory(categoryId: String) = _uiState.update {
        val expanded = it.expandedCategories
        it.copy(expandedCategories = if (categoryId in expanded) expanded - categoryId else expanded + categoryId)
    }
    fun openDialog(target: CleanupDialogTarget) = _uiState.update { it.copy(dialogTarget = target) }
    fun dismissDialog() = _uiState.update { it.copy(dialogTarget = null) }
    fun dismissMessage() = _uiState.update { it.copy(message = null, messageIsError = false) }

    fun refresh() {
        if (_uiState.value.refreshing || _uiState.value.cleaningAction != null) return
        viewModelScope.launch {
            _uiState.update { it.copy(refreshing = true) }
            runCatching { storageManager.inspect() }
                .onSuccess { usage -> _uiState.update { it.copy(usage = usage, refreshing = false) } }
                .onFailure { error ->
                    if (error is CancellationException) throw error
                    Log.e(TAG, "Inspect storage failed: ${error.message}", error)
                    _uiState.update {
                        it.copy(refreshing = false, messageIsError = true, message = "读取存储占用失败，请下拉刷新重试")
                    }
                }
            refreshWorkspaceCleanup()
        }
    }

    fun selectCleanupWorkspace(workspace: String) {
        if (workspace == _uiState.value.workspaceCleanup.selectedWorkspace) return
        _uiState.update {
            it.copy(workspaceCleanup = it.workspaceCleanup.copy(selectedWorkspace = workspace, plan = null, selectedPaths = emptySet()))
        }
        viewModelScope.launch { refreshWorkspaceCleanup() }
    }

    fun generateWorkspaceCleanupPlan() {
        val engine = workspaceCleanupEngine ?: return
        val ws = _uiState.value.workspaceCleanup.selectedWorkspace
        viewModelScope.launch {
            _uiState.update { it.copy(workspaceCleanup = it.workspaceCleanup.copy(busy = true)) }
            runCatching { engine.generatePlan(ws) }
                .onSuccess { plan ->
                    val defaultSelected = plan.items
                        .filter { it.tier == WorkspaceCleanupTier.LOW_RISK }
                        .map { it.relativePath }.toSet()
                    _uiState.update {
                        it.copy(workspaceCleanup = it.workspaceCleanup.copy(plan = plan, selectedPaths = defaultSelected, busy = false))
                    }
                }
                .onFailure { err ->
                    if (err is CancellationException) throw err
                    _uiState.update {
                        it.copy(workspaceCleanup = it.workspaceCleanup.copy(busy = false), message = "生成清理计划失败：${err.message}", messageIsError = true)
                    }
                }
        }
    }

    fun toggleWorkspacePlanPath(path: String) = _uiState.update { state ->
        val cur = state.workspaceCleanup.selectedPaths
        val next = if (path in cur) cur - path else cur + path
        state.copy(workspaceCleanup = state.workspaceCleanup.copy(selectedPaths = next))
    }

    fun applyWorkspaceCleanupPlan(modeOverride: WorkspaceDeletionMode? = null) {
        val engine = workspaceCleanupEngine ?: return
        val plan = _uiState.value.workspaceCleanup.plan ?: return
        val selected = _uiState.value.workspaceCleanup.selectedPaths
        if (selected.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(workspaceCleanup = it.workspaceCleanup.copy(busy = true)) }
            val result = engine.applyPlan(plan.planId, selectedPaths = selected, modeOverride = modeOverride)
            val msg = when (result) {
                is AppResult.Success -> "工作区清理完成：${result.data.summary}"
                is AppResult.Failure -> result.error.message
            }
            _uiState.update {
                it.copy(
                    workspaceCleanup = it.workspaceCleanup.copy(plan = null, selectedPaths = emptySet(), busy = false),
                    message = msg, messageIsError = result.isFailure,
                )
            }
            refreshWorkspaceCleanup()
        }
    }

    fun restoreWorkspaceTrash(batchId: String) {
        val engine = workspaceCleanupEngine ?: return
        val ws = _uiState.value.workspaceCleanup.selectedWorkspace
        viewModelScope.launch {
            _uiState.update { it.copy(workspaceCleanup = it.workspaceCleanup.copy(busy = true)) }
            val result = engine.restoreTrashBatch(ws, batchId)
            val msg = when (result) {
                is AppResult.Success -> "已恢复 ${result.data.restoredCount} 个文件（${formatStorageSize(result.data.restoredBytes)}）"
                is AppResult.Failure -> result.error.message
            }
            _uiState.update {
                it.copy(workspaceCleanup = it.workspaceCleanup.copy(busy = false), message = msg, messageIsError = result.isFailure)
            }
            refreshWorkspaceCleanup()
        }
    }

    fun purgeWorkspaceTrash(batchId: String? = null) {
        val engine = workspaceCleanupEngine ?: return
        val ws = _uiState.value.workspaceCleanup.selectedWorkspace
        viewModelScope.launch {
            _uiState.update { it.copy(workspaceCleanup = it.workspaceCleanup.copy(busy = true)) }
            val result = engine.purgeTrash(ws, batchId)
            val msg = when (result) {
                is AppResult.Success -> "已清空 ${result.data.purgedBatches} 批回收站，释放 ${formatStorageSize(result.data.releasedBytes)}"
                is AppResult.Failure -> result.error.message
            }
            _uiState.update {
                it.copy(workspaceCleanup = it.workspaceCleanup.copy(busy = false), message = msg, messageIsError = result.isFailure)
            }
            refreshWorkspaceCleanup()
        }
    }

    private suspend fun refreshWorkspaceCleanup() {
        val engine = workspaceCleanupEngine ?: return
        val workspaces = runCatching { workspaceNamesProvider() }.getOrDefault(listOf("default")).ifEmpty { listOf("default") }
        val selected = _uiState.value.workspaceCleanup.selectedWorkspace.takeIf { it in workspaces } ?: workspaces.first()
        val inventory = runCatching { engine.inspectInventory(selected) }.getOrNull()
        val batches = runCatching { engine.listTrashBatches(selected) }.getOrDefault(emptyList())
        _uiState.update {
            it.copy(
                workspaceCleanup = it.workspaceCleanup.copy(
                    workspaces = workspaces, selectedWorkspace = selected,
                    inventory = inventory, trashBatches = batches,
                ),
            )
        }
    }

    /** 清理扫描计划中的过期归档日志。 */
    fun quickSafeClean() = runCleanup("quick_safe", { storageManager.quickSafeClean() }) { released ->
        if (released > 0) "归档日志清理完成，已释放 ${formatStorageSize(released)}" else "暂无符合条件的过期归档日志"
    }

    /** 清理已识别项目的旧缓存，不根据通用目录名删除构建产物。 */
    fun cleanProjectBuilds(projectName: String? = null) = runCleanup(
        if (projectName != null) "project_build_$projectName" else "all_project_builds",
        { storageManager.cleanProjectBuildArtifacts(projectName) },
    ) { released ->
        val scope = projectName?.let { "项目 $it" } ?: "已识别项目"
        "已清理${scope}的缓存，释放 ${formatStorageSize(released)}"
    }

    /** 清理 Gradle / Pip / NPM / Cargo / Go / APT 的旧下载缓存。 */
    fun cleanDependencyCaches() = runCleanup("dependency_caches", { storageManager.cleanDependencyCaches() }) { released ->
        "依赖下载缓存清理完成，释放 ${formatStorageSize(released)}"
    }

    fun clearCategory(categoryId: String) = runCleanup(
        "category_$categoryId",
        { storageManager.clearCategory(categoryId).map { 0L } },
    ) { "分类清理完成" }

    fun clearEntry(categoryId: String, entryId: String, entryName: String) = runCleanup(
        "entry_$entryId", { storageManager.clearEntry(categoryId, entryId) },
    ) { released -> if (released > 0) "已清理 $entryName，释放 ${formatStorageSize(released)}" else "已清理 $entryName" }

    fun clearCache() = runCleanup("download_cache", { storageManager.clearCache().map { 0L } }) { "符合条件的依赖缓存已清理" }

    /** 统一的清理流程：串行执行、结果提示、完成后重新扫描以刷新清理计划。 */
    private fun runCleanup(action: String, operation: suspend () -> AppResult<Long>, success: (Long) -> String) {
        if (_uiState.value.cleaningAction != null || _uiState.value.refreshing) return
        viewModelScope.launch {
            _uiState.update { it.copy(cleaningAction = action, dialogTarget = null) }
            val result = operation()
            val message = if (result.isSuccess) success(result.getOrNull() ?: 0L) else {
                Log.e(TAG, "Cleanup $action failed: ${result.errorOrNull()?.message}")
                result.errorOrNull()?.message ?: "清理失败，请刷新后重试"
            }
            val newUsage = runCatching { storageManager.inspect() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull() ?: _uiState.value.usage
            _uiState.update {
                it.copy(cleaningAction = null, message = message, messageIsError = result.isFailure, usage = newUsage)
            }
        }
    }

    private companion object { const val TAG = "StorageUsage" }
}
