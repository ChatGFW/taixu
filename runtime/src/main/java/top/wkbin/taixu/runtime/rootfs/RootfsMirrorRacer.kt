package top.wkbin.taixu.runtime.rootfs

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request

internal data class MirrorCandidate<T>(
    val id: String,
    val probeUrl: String,
    val payload: T,
)

internal data class RankedMirror<T>(
    val candidate: MirrorCandidate<T>,
    val latencyMs: Long?,
) {
    val reachable: Boolean get() = latencyMs != null
}

/**
 * 多镜像并发竞速探测与排序器：
 * 对候选镜像并行发出轻量 `HEAD` 探测（短超时），按延迟由低到高排序；
 * 对不可达节点仍按原始顺位保留在队尾，确保单点异常不丢失兜底线路。
 */
internal class RootfsMirrorRacer(
    private val http: OkHttpClient,
    private val probeTimeoutMs: Long = DEFAULT_PROBE_TIMEOUT_MS,
) {
    suspend fun <T> rank(candidates: List<MirrorCandidate<T>>): List<RankedMirror<T>> {
        if (candidates.size <= 1) {
            return candidates.map { RankedMirror(it, latencyMs = 0L) }
        }
        val probeClient = http.newBuilder()
            .connectTimeout(probeTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(probeTimeoutMs, TimeUnit.MILLISECONDS)
            .callTimeout(probeTimeoutMs, TimeUnit.MILLISECONDS)
            .build()
        return coroutineScope {
            candidates.mapIndexed { originalIndex, candidate ->
                async(Dispatchers.IO) {
                    originalIndex to RankedMirror(candidate, probeLatencyMs(probeClient, candidate.probeUrl))
                }
            }.awaitAll()
                .sortedWith(
                    compareBy<Pair<Int, RankedMirror<T>>> { if (it.second.reachable) 0 else 1 }
                        .thenBy { it.second.latencyMs ?: Long.MAX_VALUE }
                        .thenBy { it.first },
                )
                .map { it.second }
        }
    }

    private fun probeLatencyMs(client: OkHttpClient, url: String): Long? {
        val startedNs = System.nanoTime()
        val request = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", PROOT_DISTRO_USER_AGENT)
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                val code = response.code
                // OCI `/v2/` 正常可用时会返回 401 WWW-Authenticate challenge，也视为健康可达
                if (code in 200..399 || code == 401) {
                    ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_PROBE_TIMEOUT_MS = 4_000L
    }
}

/**
 * 线程安全指数平滑下载速率与 ETA 估算器。
 */
internal class DownloadSpeedMeter(
    private val clockNanos: () -> Long = System::nanoTime,
) {
    private var lastSampleNanos: Long = clockNanos()
    private var lastSampleBytes: Long = 0L
    private var initialized: Boolean = false
    private var emaBytesPerSecond: Double = 0.0

    @Synchronized
    fun reset(initialBytes: Long = 0L) {
        lastSampleNanos = clockNanos()
        lastSampleBytes = initialBytes.coerceAtLeast(0L)
        initialized = false
        emaBytesPerSecond = 0.0
    }

    @Synchronized
    fun record(downloadedBytes: Long, totalBytes: Long?): Pair<Long?, Long?> {
        val now = clockNanos()
        val deltaNanos = now - lastSampleNanos
        val deltaBytes = downloadedBytes - lastSampleBytes
        if (deltaNanos >= SAMPLE_INTERVAL_NANOS && deltaBytes > 0L) {
            val instantBps = deltaBytes.toDouble() * 1_000_000_000.0 / deltaNanos.toDouble()
            emaBytesPerSecond = if (!initialized) {
                initialized = true
                instantBps
            } else {
                EMA_ALPHA * instantBps + (1.0 - EMA_ALPHA) * emaBytesPerSecond
            }
            lastSampleNanos = now
            lastSampleBytes = downloadedBytes
        }
        val bps = if (initialized && emaBytesPerSecond >= 1.0) emaBytesPerSecond.toLong() else null
        val eta = if (bps != null && bps > 0L && totalBytes != null && totalBytes >= downloadedBytes) {
            (totalBytes - downloadedBytes) / bps
        } else {
            null
        }
        return bps to eta
    }

    private companion object {
        const val SAMPLE_INTERVAL_NANOS = 250_000_000L
        const val EMA_ALPHA = 0.35
    }
}
