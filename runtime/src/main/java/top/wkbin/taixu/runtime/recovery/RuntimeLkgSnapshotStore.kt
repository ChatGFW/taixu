package top.wkbin.taixu.runtime.recovery

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import top.wkbin.taixu.runtime.RuntimePathManager
import top.wkbin.taixu.runtime.proot.ProotGuestPathResolver

@Serializable
data class DistroLkgSnapshot(
    val distroId: String,
    val rootfsVersion: String? = null,
    val rootfsDigest: String? = null,
    val osId: String? = null,
    val osVersionId: String? = null,
    val installedTools: List<String> = emptyList(),
    val profileDigests: Map<String, String> = emptyMap(),
    val recordedAtMs: Long,
)

data class LkgDriftReport(
    val baselineRecordedAtMs: Long,
    val versionChanged: Boolean,
    val digestChanged: Boolean,
    val osIdentityChanged: Boolean,
    val addedTools: List<String>,
    val removedTools: List<String>,
    val modifiedProfiles: List<String>,
) {
    val hasDrift: Boolean
        get() = versionChanged ||
            digestChanged ||
            osIdentityChanged ||
            addedTools.isNotEmpty() ||
            removedTools.isNotEmpty() ||
            modifiedProfiles.isNotEmpty()
}

/**
 * Last-Known-Good (LKG) 发行版健康基线快照仓库（净室移植自 dsh-Go `LastKnownGood`）。
 *
 * 将最近一次健康运行时的 RootFS 版本/摘要、`/etc/os-release` 身份、已装工具清单以及启动配置
 * 摘要原子保存在 `metadata/<distro>/lkg.json`（与 RootFS 分离）；SafeMode 下拒绝覆盖基线。
 */
class RuntimeLkgSnapshotStore(
    private val pathManager: RuntimePathManager,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun captureCurrent(
        distroId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): DistroLkgSnapshot {
        val safeId = distroId.lowercase().trim()
        val rootfsDir = pathManager.rootfsDir(safeId)
        val homeDir = pathManager.homeDir(safeId)
        val optDir = pathManager.taixuRootDir(safeId)
        val layout = ProotGuestPathResolver.MountLayout(
            rootfsDir = rootfsDir,
            homeDir = homeDir,
            optDir = optDir,
        )

        val (osId, osVersionId) = readOsRelease(layout)
        val installedTools = pathManager.taixuToolsDir(safeId)
            .takeIf { it.isDirectory }
            ?.listFiles()
            ?.filter { it.isDirectory }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()

        val profileDigests = linkedMapOf<String, String>()
        for (guestPath in TRACKED_PROFILES) {
            val file = ProotGuestPathResolver.resolve(layout, guestPath) ?: continue
            runCatching { sha256File(file) }.getOrNull()?.let { digest ->
                profileDigests[guestPath] = digest
            }
        }

        return DistroLkgSnapshot(
            distroId = safeId,
            rootfsVersion = pathManager.rootfsVersion(safeId),
            rootfsDigest = pathManager.rootfsDigest(safeId),
            osId = osId,
            osVersionId = osVersionId,
            installedTools = installedTools,
            profileDigests = profileDigests,
            recordedAtMs = nowMs,
        )
    }

    @Synchronized
    fun load(distroId: String): DistroLkgSnapshot? {
        val file = snapshotFile(distroId)
        if (!file.isFile) return null
        return runCatching {
            json.decodeFromString<DistroLkgSnapshot>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    @Synchronized
    fun save(snapshot: DistroLkgSnapshot) {
        val target = snapshotFile(snapshot.distroId)
        target.parentFile?.mkdirs()
        val encoded = json.encodeToString(DistroLkgSnapshot.serializer(), snapshot) + "\n"
        val tmp = File(target.parentFile, "${target.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(encoded.toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: UnsupportedOperationException) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** 仅在非救援（SafeMode != ON）健康运行时刷新基线，避免损坏状态覆盖 LKG。 */
    @Synchronized
    fun pinIfHealthy(
        distroId: String,
        inSafeMode: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): DistroLkgSnapshot? {
        if (inSafeMode) return null
        val snapshot = captureCurrent(distroId, nowMs)
        save(snapshot)
        return snapshot
    }

    fun diffAgainstLkg(distroId: String): LkgDriftReport? {
        val baseline = load(distroId) ?: return null
        val current = captureCurrent(distroId)
        val baselineTools = baseline.installedTools.toSet()
        val currentTools = current.installedTools.toSet()

        val allProfiles = (baseline.profileDigests.keys + current.profileDigests.keys).toSortedSet()
        val modifiedProfiles = allProfiles.filter { key ->
            baseline.profileDigests[key] != current.profileDigests[key]
        }

        return LkgDriftReport(
            baselineRecordedAtMs = baseline.recordedAtMs,
            versionChanged = baseline.rootfsVersion != current.rootfsVersion,
            digestChanged = baseline.rootfsDigest != current.rootfsDigest,
            osIdentityChanged = baseline.osId != current.osId || baseline.osVersionId != current.osVersionId,
            addedTools = (currentTools - baselineTools).sorted(),
            removedTools = (baselineTools - currentTools).sorted(),
            modifiedProfiles = modifiedProfiles,
        )
    }

    private fun snapshotFile(distroId: String): File =
        File(pathManager.metadataDir(distroId.lowercase().trim()), "lkg.json")

    private fun readOsRelease(layout: ProotGuestPathResolver.MountLayout): Pair<String?, String?> {
        val osReleaseFile = ProotGuestPathResolver.resolve(layout, "/etc/os-release") ?: return null to null
        val lines = runCatching { osReleaseFile.readLines(Charsets.UTF_8) }.getOrNull() ?: return null to null
        fun extract(key: String): String? = lines.firstOrNull { it.startsWith("$key=") }
            ?.substringAfter('=')
            ?.trim()
            ?.trim('"', '\'')
            ?.takeIf { it.isNotEmpty() }
        return extract("ID") to extract("VERSION_ID")
    }

    private fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        val TRACKED_PROFILES = listOf(
            "/root/.bashrc",
            "/root/.profile",
            "/root/.env",
            "/opt/taixu/.env",
        )
    }
}
