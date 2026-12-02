package top.wkbin.taixu.storage

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import top.wkbin.taixu.core.datastore.StorageMaintenancePreferences
import top.wkbin.taixu.runtime.LinuxRuntime
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.StorageManager
import top.wkbin.taixu.runtime.cleanup.StorageMaintenanceScheduler
import top.wkbin.taixu.runtime.cleanup.WorkspaceTrashManager

/**
 * 低打扰周期存储维护 Worker（默认关闭）：
 * - 仅处理零业务副作用项：死进程 PRoot 残留、超 7 天归档日志、超 7 天浏览器截图、到期（7 天）工作区回收站批次；
 * - 绝不触碰依赖下载缓存、项目构建缓存或工作区用户文件；
 * - 若终端/任务/后台服务正在运行（withStorageCleanup 互斥拒绝），自动退避重试，静默记录摘要不弹通知打扰。
 */
class PeriodicStorageCleanupWorker(
    appContext: Context,
    params: WorkerParameters,
    private val preferences: StorageMaintenancePreferences,
    private val storageManager: StorageManager,
    private val pathManager: RuntimePathManager,
    private val linuxRuntime: LinuxRuntime,
    private val trashManager: WorkspaceTrashManager,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!preferences.autoCleanupEnabled.first()) return Result.success()
        return try {
            storageManager.inspect()
            val safeResult = storageManager.quickSafeClean()
            if (safeResult.isFailure) {
                val msg = safeResult.errorOrNull()?.message.orEmpty()
                Log.w(TAG, "周期存储维护暂缓：$msg")
                return if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
            }
            var totalFreed = safeResult.getOrNull() ?: 0L
            var expiredBatches = 0
            val now = System.currentTimeMillis()
            linuxRuntime.withStorageCleanup {
                val roots = buildList {
                    add(pathManager.workspaceDir)
                    pathManager.workspaceDir.listFiles()
                        ?.filter { it.isDirectory && !it.name.startsWith(".") }
                        ?.let(::addAll)
                }
                for (root in roots) {
                    val purged = trashManager.purgeExpired(root, now)
                    expiredBatches += purged.purgedBatches
                    totalFreed += purged.releasedBytes
                }
            }
            val stamp = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(now))
            val summary = buildString {
                append(stamp).append(" 自动维护：释放 ").append(formatBytes(totalFreed))
                if (expiredBatches > 0) append("（含到期回收站 $expiredBatches 批）")
            }
            preferences.setLastRunSummary(summary)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "周期存储维护异常：${error.message}")
            if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.success()
        }
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    }

    companion object {
        const val UNIQUE_WORK_NAME = "taixu_periodic_storage_cleanup"
        private const val MAX_RETRIES = 3
        private const val TAG = "PeriodicStorageCleanup"
    }
}

class WorkManagerStorageMaintenanceScheduler(
    private val context: Context,
) : StorageMaintenanceScheduler {
    override fun syncSchedule(enabled: Boolean, onlyCharging: Boolean) {
        val workManager = WorkManager.getInstance(context)
        if (!enabled) {
            workManager.cancelUniqueWork(PeriodicStorageCleanupWorker.UNIQUE_WORK_NAME)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiresCharging(onlyCharging)
            .build()
        val request = PeriodicWorkRequestBuilder<PeriodicStorageCleanupWorker>(24, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        workManager.enqueueUniquePeriodicWork(
            PeriodicStorageCleanupWorker.UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}
