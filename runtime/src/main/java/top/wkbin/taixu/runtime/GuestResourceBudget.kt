package top.wkbin.taixu.runtime

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock

/**
 * 温控降载 30 秒冷却迟滞策略（参考 dsh-Go ThermalPolicy 设计）：
 * - 当设备温控达到 MODERATE (2) 及以上时立即进入轻载模式；
 * - 温控回落到 LIGHT/NONE (<2) 后需持续维持 [recoveryMs]（基于单调时钟）才退出轻载，
 *   避免温度在临界线附近频繁抖动导致并发度反复震荡；未知系统状态码不会解除轻载。
 */
internal class GuestThermalPolicy(private val recoveryMs: Long = RECOVERY_MS) {
    var status: Int? = null
        private set
    var lightweight: Boolean = false
        private set
    var coolSinceMs: Long? = null
        private set

    @Synchronized
    fun update(value: Int?, nowElapsedMs: Long): Boolean {
        if (value == null || value !in 0..6) {
            return lightweight
        }
        status = value
        if (value >= GuestResourceRules.THERMAL_STATUS_MODERATE) {
            lightweight = true
            coolSinceMs = null
        } else if (lightweight && coolSinceMs == null) {
            coolSinceMs = nowElapsedMs
        }
        advance(nowElapsedMs)
        return lightweight
    }

    @Synchronized
    fun advance(nowElapsedMs: Long): Boolean {
        val since = coolSinceMs ?: return false
        val current = status ?: return false
        if (current !in 0 until GuestResourceRules.THERMAL_STATUS_MODERATE) return false
        if (nowElapsedMs < since || nowElapsedMs - since < recoveryMs) return false
        lightweight = false
        coolSinceMs = null
        return true
    }

    companion object {
        const val RECOVERY_MS = 30_000L
    }
}

/**
 * 基于设备物理内存、核心数与系统温控等级（`PowerManager.THERMAL_STATUS_*`）计算客态
 * Node/UV 运行时的自适应资源预算（`NODE_OPTIONS` 与 `UV_THREADPOOL_SIZE`）。
 *
 * - 物理内存与核数在进程期内缓存在内存，避免每次启动 PRoot 重复读取系统服务；
 * - 温控状态在 API 29+ 每次启动实时采样，并通过 [GuestThermalPolicy] 在回落后保持 30 秒冷却迟滞。
 */
internal object GuestResourceRules {
    private const val MIB = 1024L * 1024L
    const val LOW_MEMORY_THRESHOLD_BYTES = 5L * 1024L * MIB
    const val THERMAL_STATUS_MODERATE = 2

    fun oldSpaceMiB(totalMemoryBytes: Long?): Int {
        if (totalMemoryBytes == null || totalMemoryBytes <= 0L) return 512
        val quarterMiB = totalMemoryBytes / MIB / 4L
        return ((quarterMiB / 128L) * 128L).coerceIn(512L, 2048L).toInt()
    }

    fun isLightweight(
        lowRam: Boolean?,
        totalMemoryBytes: Long?,
        availableProcessors: Int?,
        thermalStatus: Int?,
        thermalLightweight: Boolean = false,
    ): Boolean {
        if (lowRam == true) return true
        if (totalMemoryBytes != null && totalMemoryBytes in 1L until LOW_MEMORY_THRESHOLD_BYTES) return true
        if (availableProcessors != null && availableProcessors in 1..2) return true
        if (thermalLightweight) return true
        if (thermalStatus != null && thermalStatus >= THERMAL_STATUS_MODERATE) return true
        return false
    }

    fun threadPoolSize(availableProcessors: Int?, lightweight: Boolean): Int {
        val ceiling = if (lightweight) 2 else 4
        return (availableProcessors?.takeIf { it > 0 } ?: 4).coerceIn(1, ceiling)
    }

    fun buildEnvironmentDefaults(
        totalMemoryBytes: Long?,
        lowRam: Boolean?,
        availableProcessors: Int?,
        thermalStatus: Int?,
        thermalLightweight: Boolean = false,
    ): Map<String, String> {
        val light = isLightweight(lowRam, totalMemoryBytes, availableProcessors, thermalStatus, thermalLightweight)
        return linkedMapOf(
            "NODE_OPTIONS" to "--max-old-space-size=${oldSpaceMiB(totalMemoryBytes)}",
            "UV_THREADPOOL_SIZE" to threadPoolSize(availableProcessors, light).toString(),
        )
    }
}

internal object GuestResourceBudget {
    private data class StaticCapacity(
        val lowRam: Boolean?,
        val totalMemoryBytes: Long?,
        val availableProcessors: Int?,
    )

    @Volatile
    private var cachedCapacity: StaticCapacity? = null
    private val thermalPolicy = GuestThermalPolicy()

    fun environmentFor(context: Context): Map<String, String> {
        val capacity = readCapacity(context)
        val thermal = readThermalStatus(context)
        val thermalLightweight = thermalPolicy.update(thermal, SystemClock.elapsedRealtime())
        return GuestResourceRules.buildEnvironmentDefaults(
            totalMemoryBytes = capacity.totalMemoryBytes,
            lowRam = capacity.lowRam,
            availableProcessors = capacity.availableProcessors,
            thermalStatus = thermal,
            thermalLightweight = thermalLightweight,
        )
    }

    private fun readCapacity(context: Context): StaticCapacity {
        cachedCapacity?.let { return it }
        val am = runCatching {
            context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        }.getOrNull()
        val lowRam = runCatching { am?.isLowRamDevice }.getOrNull()
        val totalBytes = runCatching {
            am?.let { ActivityManager.MemoryInfo().also(it::getMemoryInfo).totalMem.takeIf { m -> m > 0L } }
        }.getOrNull()
        val cpus = runCatching { Runtime.getRuntime().availableProcessors().takeIf { it > 0 } }.getOrNull()
        return StaticCapacity(lowRam, totalBytes, cpus).also { cachedCapacity = it }
    }

    private fun readThermalStatus(context: Context): Int? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.currentThermalStatus
        }.getOrNull()
    }
}
