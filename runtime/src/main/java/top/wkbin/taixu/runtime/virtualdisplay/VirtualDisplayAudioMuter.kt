package top.wkbin.taixu.runtime.virtualdisplay

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import top.wkbin.taixu.core.common.logging.AppLogger

/** 按「包名 + Android 用户空间 ID」标识静音目标，避免误伤分身/工作资料副本。 */
@Serializable
data class AppAudioKey(val packageName: String, val userId: Int = 0) {
    fun storageKey(): String = if (userId == 0) packageName else "$packageName@$userId"
}

@Serializable
internal data class AudioMuteLedgerEntry(
    val packageName: String,
    val userId: Int = 0,
    val originalMode: String,
)

/**
 * 虚拟屏后台静音引用计数与持久化账本（对照 Mika `AppMuter` / `AudioMuteLedger` 适配）。
 *
 * - 启动前先记录原 `PLAY_AUDIO` 模式至账本再设为 `ignore`；
 * - 跳过本应用、系统 UI 与当前在主屏可见的 App；
 * - 多会话共享同一 App 时仅最后一个释放才恢复；
 * - 进程崩溃重启后可通过 [restoreOrphanedMutes] 还原上次遗留静音。
 */
class VirtualDisplayAudioMuter(
    private val ownPackageName: String,
    private val ledgerFile: File? = null,
    private val runShell: suspend (String) -> String?,
    private val isVisibleOnMainScreen: (String) -> Boolean = { false },
    private val logger: AppLogger? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val sessionApps = HashMap<String, MutableSet<AppAudioKey>>()
    private val refCounts = HashMap<AppAudioKey, Int>()
    private val originalModes = ConcurrentHashMap<AppAudioKey, String>()
    private val fallbackMuteWarnings = ConcurrentHashMap.newKeySet<AppAudioKey>()

    /** 为会话静音目标应用；若跳过（自身/系统/主屏可见/非法包名）则返回 false。 */
    suspend fun muteForSession(sessionId: String, packageName: String, userId: Int = 0): Boolean {
        val pkg = packageName.trim()
        if (!isValidPackageName(pkg) || userId < 0 || !shouldMute(pkg)) return false
        val key = AppAudioKey(pkg, userId)
        mutex.withLock {
            val apps = sessionApps.getOrPut(sessionId) { LinkedHashSet() }
            if (!apps.add(key)) return true
            val count = (refCounts[key] ?: 0) + 1
            refCounts[key] = count
            if (count == 1) {
                // 若此前恢复失败，originalModes 仍保留原始 mode，避免读回 "ignore" 覆盖真实原值。
                if (!originalModes.containsKey(key)) {
                    val original = parseAppOpsMode(runShell(getPlayAudioCommand(key))) ?: MODE_ALLOW
                    originalModes[key] = original
                    persistLedgerLockedSafe()
                }
                val output = runShell(setPlayAudioCommand(key, MODE_IGNORE))
                if (output == null) {
                    logger?.w("[VD-Audio] 静音命令无响应 pkg=${key.storageKey()}")
                }
            }
        }
        return true
    }

    /** 将 App 挪回主屏时立即还回声音，不影响其他会话占用。 */
    suspend fun releasePackage(sessionId: String, packageName: String, userId: Int = 0) {
        val pkg = packageName.trim()
        if (!isValidPackageName(pkg) || userId < 0) return
        val key = AppAudioKey(pkg, userId)
        mutex.withLock {
            val apps = sessionApps[sessionId] ?: return
            if (!apps.remove(key)) return
            if (decrementLocked(key)) restoreKeyLocked(key)
        }
    }

    /** 释放整个会话持有的所有静音引用。 */
    suspend fun restoreSession(sessionId: String) {
        mutex.withLock {
            val apps = sessionApps.remove(sessionId) ?: return
            apps.filter { decrementLocked(it) }.forEach { restoreKeyLocked(it) }
        }
    }

    fun hasPendingLedgerEntries(): Boolean = readLedgerEntries().isNotEmpty()

    /** 进程启动/恢复时还原账本中遗留且当前无活跃会话占用的静音记录。 */
    suspend fun restoreOrphanedMutes(): Int {
        val entries = readLedgerEntries()
        var restored = 0
        mutex.withLock {
            // 先把所有待恢复条目预装载进 originalModes，防止恢复第 1 条时误删整份账本文件。
            val candidates = entries.mapNotNull { entry ->
                val key = AppAudioKey(entry.packageName, entry.userId)
                if ((refCounts[key] ?: 0) > 0) null
                else key.also { originalModes.putIfAbsent(it, entry.originalMode) }
            }
            for (key in candidates) {
                if (restoreKeyLocked(key)) restored++
            }
        }
        return restored
    }

    /**
     * 检查 `dumpsys audio` 中是否有已静音但仍在发声的包名，记录二次降级提示标记。
     */
    fun auditAudiblePackages(dumpsysAudioOutput: String): Set<String> {
        val audible = parseAudiblePackagesFromDumpsys(dumpsysAudioOutput)
        val leaking = LinkedHashSet<String>()
        for (pkg in audible) {
            val matchedKey = originalModes.keys.firstOrNull { it.packageName == pkg } ?: continue
            fallbackMuteWarnings += matchedKey
            leaking += pkg
        }
        return leaking
    }

    fun needsFallbackMute(packageName: String, userId: Int = 0): Boolean =
        AppAudioKey(packageName.trim(), userId) in fallbackMuteWarnings

    private fun shouldMute(pkg: String): Boolean {
        if (pkg.isEmpty() || pkg == ownPackageName || pkg in SYSTEM_EXEMPT_PACKAGES) return false
        if (isVisibleOnMainScreen(pkg)) return false
        return true
    }

    private fun decrementLocked(key: AppAudioKey): Boolean {
        val next = (refCounts[key] ?: 0) - 1
        return if (next <= 0) {
            refCounts.remove(key)
            true
        } else {
            refCounts[key] = next
            false
        }
    }

    private suspend fun restoreKeyLocked(key: AppAudioKey): Boolean {
        val restoreMode = originalModes[key]?.takeIf { it in ALLOWED_MODES && it != MODE_DEFAULT } ?: MODE_ALLOW
        val output = runShell(setPlayAudioCommand(key, restoreMode))
        if (output == null) {
            logger?.w("[VD-Audio] 恢复静音失败，保留账本记录等待重试 pkg=${key.storageKey()}")
            return false
        }
        originalModes.remove(key)
        fallbackMuteWarnings.remove(key)
        persistLedgerLockedSafe()
        return true
    }

    private fun persistLedgerLockedSafe() {
        val file = ledgerFile ?: return
        runCatching {
            val snapshot = originalModes.entries.map { (k, mode) ->
                AudioMuteLedgerEntry(k.packageName, k.userId, mode)
            }
            if (snapshot.isEmpty()) {
                file.delete()
                return@runCatching
            }
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.encodeToString(snapshot))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    private fun readLedgerEntries(): List<AudioMuteLedgerEntry> {
        val file = ledgerFile ?: return emptyList()
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<AudioMuteLedgerEntry>>(file.readText()).filter { entry ->
                isValidPackageName(entry.packageName) && entry.userId >= 0 && entry.originalMode in ALLOWED_MODES
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        const val MODE_ALLOW = "allow"
        const val MODE_IGNORE = "ignore"
        const val MODE_DEFAULT = "default"
        private val ALLOWED_MODES = setOf(MODE_ALLOW, MODE_IGNORE, "deny", MODE_DEFAULT, "foreground")
        private val PACKAGE_NAME_REGEX = Regex("""^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+$""")
        private val SYSTEM_EXEMPT_PACKAGES = setOf("android", "com.android.systemui")
        private val PLAYBACK_PKG_REGEX = Regex("""(?:state:started|playerState=started).*?(?:package:|pkg=)([A-Za-z][A-Za-z0-9_.]*)""", RegexOption.IGNORE_CASE)
        private val MUTED_MARKER_REGEX = Regex("""mutedState\s*=\s*(?!\s*$|\s*0\b|\s*none\b|\s*\[\s*\])""", RegexOption.IGNORE_CASE)

        fun isValidPackageName(packageName: String): Boolean = PACKAGE_NAME_REGEX.matches(packageName)

        private fun validateKeyAndMode(key: AppAudioKey, mode: String? = null) {
            require(isValidPackageName(key.packageName)) { "Invalid package name: ${key.packageName}" }
            require(key.userId >= 0) { "Invalid userId: ${key.userId}" }
            if (mode != null) require(mode in ALLOWED_MODES) { "Invalid appops mode: $mode" }
        }

        fun getPlayAudioCommand(key: AppAudioKey): String {
            validateKeyAndMode(key)
            return if (key.userId == 0) "cmd appops get ${key.packageName} PLAY_AUDIO"
            else "cmd appops get --user ${key.userId} ${key.packageName} PLAY_AUDIO"
        }

        fun setPlayAudioCommand(key: AppAudioKey, mode: String): String {
            validateKeyAndMode(key, mode)
            return if (key.userId == 0) "cmd appops set ${key.packageName} PLAY_AUDIO $mode"
            else "cmd appops set --user ${key.userId} ${key.packageName} PLAY_AUDIO $mode"
        }

        fun parseAppOpsMode(output: String?): String? {
            val raw = output?.trim()?.lowercase().orEmpty()
            return when {
                "ignore" in raw -> MODE_IGNORE
                "deny" in raw -> "deny"
                "allow" in raw -> MODE_ALLOW
                "foreground" in raw -> "foreground"
                "default" in raw -> MODE_DEFAULT
                else -> null
            }
        }

        /** 解析 `dumpsys audio` 中正在播放（started）且未被系统静音原因拦住的包名。 */
        fun parseAudiblePackagesFromDumpsys(dumpsysAudioOutput: String): Set<String> {
            val result = LinkedHashSet<String>()
            dumpsysAudioOutput.lineSequence().forEach { line ->
                if (MUTED_MARKER_REGEX.containsMatchIn(line)) return@forEach
                val match = PLAYBACK_PKG_REGEX.find(line) ?: return@forEach
                val pkg = match.groupValues.getOrNull(1)?.trim().orEmpty()
                if (pkg.isNotEmpty()) result += pkg
            }
            return result
        }
    }
}
