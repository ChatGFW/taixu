package top.wkbin.taixu.runtime.provider

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * RootFS 维护模式状态中心（净室移植自 dsh-Go `#3319`）：
 * - 开启后停机并锁定容器命令执行，同时通过 SAF 临时暴露指定发行版 `rootfs` 目录供外部文件管理器检修；
 * - 关闭后立即撤销 SAF URI 授权、通知外部文件管理器刷新目录列表并解锁容器运行。
 */
object RootfsMaintenanceState {

    private val DISTRO_ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{0,31}$")
    private val _activeDistro = MutableStateFlow<String?>(null)
    val activeDistro: StateFlow<String?> = _activeDistro.asStateFlow()

    internal fun flagFile(appFilesDir: File): File =
        File(appFilesDir, "linux-runtime/metadata/rootfs-maintenance.flag")

    fun activeDistroId(appFilesDir: File): String? {
        val file = flagFile(appFilesDir)
        val raw = runCatching { if (file.isFile) file.readText(Charsets.UTF_8).trim().lowercase() else "" }
            .getOrDefault("")
        val resolved = raw.takeIf { it.isNotEmpty() && DISTRO_ID_REGEX.matches(it) }
        _activeDistro.value = resolved
        return resolved
    }

    fun isActive(appFilesDir: File): Boolean = activeDistroId(appFilesDir) != null

    fun enter(appFilesDir: File, distroId: String): String {
        val normalized = distroId.trim().lowercase()
        require(DISTRO_ID_REGEX.matches(normalized)) { "非法发行版标识：$distroId" }
        val file = flagFile(appFilesDir)
        file.parentFile?.mkdirs()
        file.writeText("$normalized\n", Charsets.UTF_8)
        _activeDistro.value = normalized
        return normalized
    }

    fun exit(appFilesDir: File) {
        val file = flagFile(appFilesDir)
        if (file.exists()) {
            runCatching { file.delete() }
        }
        _activeDistro.value = null
    }

    fun notifyAndRevokeSafGrants(context: Context, authority: String) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            context.revokeUriPermission(
                DocumentsContract.buildDocumentUri(authority, TaiXuDocumentPaths.DOMAIN_ROOTFS),
                flags,
            )
        }
        runCatching {
            context.revokeUriPermission(
                DocumentsContract.buildTreeDocumentUri(authority, TaiXuDocumentPaths.DOMAIN_ROOTFS),
                flags,
            )
        }
        val resolver = context.contentResolver
        runCatching { resolver.notifyChange(DocumentsContract.buildRootsUri(authority), null) }
        runCatching {
            resolver.notifyChange(
                DocumentsContract.buildChildDocumentsUri(authority, TaiXuDocumentPaths.ROOT_DOC_ID),
                null,
            )
        }
    }
}
