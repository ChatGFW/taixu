package top.wkbin.taixu.runtime

import android.content.Context
import android.net.ConnectivityManager
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import top.wkbin.taixu.core.common.logging.AppLogger

internal enum class DnsSyncOutcome(val wire: String) {
    WRITTEN("written"),
    UNCHANGED("unchanged"),
    FAILED("failed"),
}

internal enum class DnsSyncSource(val wire: String) {
    START("start"),
    NETWORK("network"),
}

/**
 * 幂等、去噪的结构化 DNS 配置日志格式化器（净室移植自 dsh-Go DnsConfigLog）：
 * 仅记录地址列表、耗时与阶段状态，不打印宿主网络名称/异常栈详情；
 * 连续重复的网络回调若未发生实际写入则抑制冗余日志。
 */
internal class DnsSyncLog {
    private var lastDetail: String? = null

    @Synchronized
    fun formatLine(
        outcome: DnsSyncOutcome,
        servers: List<String>,
        networkRead: String,
        source: DnsSyncSource,
        elapsedMs: Long,
        errorKind: String? = null,
    ): String? {
        val formattedServers = servers.take(4).mapIndexed { i, addr ->
            "ns${i + 1}=${if (SandboxDnsSync.isUsableAddress(addr)) addr else "invalid"}"
        }.joinToString(",")
        val detail = buildString {
            append("result=").append(outcome.wire)
            append(" servers=").append(formattedServers.ifEmpty { "none" })
            append(" networkRead=").append(networkRead)
            if (outcome == DnsSyncOutcome.FAILED && !errorKind.isNullOrBlank()) {
                append(" error=").append(errorKind)
            }
        }
        val repeated = detail == lastDetail
        lastDetail = detail
        if (source == DnsSyncSource.NETWORK && repeated && outcome != DnsSyncOutcome.WRITTEN) {
            return null
        }
        return "[taixu] resolv.conf: source=${source.wire} elapsedMs=$elapsedMs $detail"
    }
}

/**
 * 客态 `/etc/resolv.conf` 动态同步器：
 * - 优先从宿主 `ConnectivityManager` 读取当前活跃网络的 DNS 服务器，若不可得则回落国内+通用公共解析节点；
 * - 保留 `options timeout:2 attempts:2 single-request-reopen` 防 PRoot/glibc AAAA 超时连累 A 记录；
 * - 自动清理 OCI 镜像遗留的悬空 `systemd-resolve` 符号链接，且内容未变化时跳过落盘避免无谓 IO。
 */
internal object SandboxDnsSync {
    val FALLBACK_SERVERS = listOf("223.5.5.5", "114.114.114.114", "1.1.1.1", "8.8.8.8")
    const val OPTIONS_LINE = "options timeout:2 attempts:2 single-request-reopen"

    private val syncLock = Any()
    private val dnsLog = DnsSyncLog()

    fun isUsableAddress(raw: String): Boolean {
        val s = raw.trim()
        if (s.length !in 1..45) return false
        if (!s.contains('.') && !s.contains(':')) return false
        if (s.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' && it != '.' && it != ':' }) {
            return false
        }
        if (s == "0.0.0.0" || s == "::" || s == "::1" || s.startsWith("127.")) return false
        return true
    }

    fun buildResolvConfContent(systemServers: List<String>): Pair<String, List<String>> {
        val chosen = linkedSetOf<String>()
        systemServers.asSequence().filter(::isUsableAddress).take(3).forEach(chosen::add)
        for (fallback in FALLBACK_SERVERS) {
            if (chosen.size >= 4) break
            chosen.add(fallback)
        }
        val list = chosen.toList()
        val content = buildString {
            list.forEach { append("nameserver ").append(it).append('\n') }
            append(OPTIONS_LINE).append('\n')
        }
        return content to list
    }

    fun readSystemDnsServers(context: Context?): Pair<List<String>, String> {
        if (context == null) return emptyList<String>() to "unavailable"
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching emptyList<String>() to "unavailable"
            val network = cm.activeNetwork ?: return@runCatching emptyList<String>() to "empty"
            val links = cm.getLinkProperties(network) ?: return@runCatching emptyList<String>() to "empty"
            val addrs = links.dnsServers
                .mapNotNull { it.hostAddress?.trim() }
                .filter(::isUsableAddress)
                .distinct()
            addrs to if (addrs.isEmpty()) "empty" else "system"
        }.getOrElse { emptyList<String>() to "failed" }
    }

    fun sync(
        etcDir: File,
        context: Context? = null,
        source: DnsSyncSource = DnsSyncSource.START,
        logger: AppLogger? = null,
    ): DnsSyncOutcome {
        val startedNs = System.nanoTime()
        val (systemServers, networkRead) = readSystemDnsServers(context)
        val (content, resolvedServers) = buildResolvConfContent(systemServers)
        var outcome = DnsSyncOutcome.FAILED
        var errorKind: String? = null
        try {
            synchronized(syncLock) {
                if (!etcDir.isDirectory && !etcDir.mkdirs()) {
                    error("Cannot create ${etcDir.absolutePath}")
                }
                val resolvConf = File(etcDir, "resolv.conf")
                val resolvPath = resolvConf.toPath()
                val isSymlink = runCatching { Files.isSymbolicLink(resolvPath) }.getOrDefault(false)
                if (!isSymlink && resolvConf.isFile && runCatching { resolvConf.readText() }.getOrNull() == content) {
                    outcome = DnsSyncOutcome.UNCHANGED
                } else {
                    if (isSymlink) {
                        resolvConf.delete()
                    }
                    val tmp = File(etcDir, "resolv.conf.tmp")
                    tmp.writeText(content)
                    runCatching {
                        Files.move(tmp.toPath(), resolvPath, StandardCopyOption.REPLACE_EXISTING)
                    }.getOrElse {
                        tmp.delete()
                        resolvConf.writeText(content)
                    }
                    outcome = DnsSyncOutcome.WRITTEN
                }
            }
        } catch (e: Exception) {
            outcome = DnsSyncOutcome.FAILED
            errorKind = e.javaClass.simpleName
        }
        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        dnsLog.formatLine(outcome, resolvedServers, networkRead, source, elapsedMs, errorKind)?.let { line ->
            if (outcome == DnsSyncOutcome.FAILED) logger?.w(line)
            else logger?.i(line)
        }
        return outcome
    }
}
