package top.wkbin.taixu.runtime.tawcroot

import android.os.Build
import java.io.File

/**
 * `libtawcroot.so`（基于 seccomp + SIGSYS 的无 ptrace 容器启动器）宿主可用性检查。
 */
object TawcrootAvailability {
    const val LIBRARY_NAME = "libtawcroot.so"
    const val MIN_API_LEVEL = 29

    enum class Status {
        READY,
        API_TOO_OLD,
        NOT_BUNDLED,
    }

    fun check(
        nativeLibraryDir: String?,
        apiLevel: Int = Build.VERSION.SDK_INT,
    ): Status {
        if (apiLevel < MIN_API_LEVEL) return Status.API_TOO_OLD
        return if (binaryFile(nativeLibraryDir) != null) Status.READY else Status.NOT_BUNDLED
    }

    fun binaryFile(nativeLibraryDir: String?): File? {
        val dir = nativeLibraryDir?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val file = File(dir, LIBRARY_NAME)
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    fun statusSummary(
        nativeLibraryDir: String?,
        apiLevel: Int = Build.VERSION.SDK_INT,
    ): String = when (check(nativeLibraryDir, apiLevel)) {
        Status.READY -> "已就绪（Android $apiLevel · seccomp + SIGSYS 免 ptrace 加速可用）"
        Status.API_TOO_OLD -> "不可用（需要 Android 10 / API 29+，当前 API $apiLevel，自动回退 PRoot）"
        Status.NOT_BUNDLED -> "当前安装包未携带 $LIBRARY_NAME（自动回退 PRoot）"
    }
}
