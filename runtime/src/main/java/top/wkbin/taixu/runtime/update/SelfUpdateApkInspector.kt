package top.wkbin.taixu.runtime.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

data class InstalledAppSnapshot(
    val identity: SelfUpdateApkIdentity,
    val sourceApk: File,
    val lastUpdateTime: Long,
)

class SelfUpdateApkInspector(private val context: Context) {
    private val packageManager: PackageManager get() = context.packageManager

    fun installedSnapshot(): InstalledAppSnapshot {
        val pkgName = context.packageName
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageManager.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(pkgName, PackageManager.GET_SIGNATURES)
        }
        val sourcePath = info.applicationInfo?.sourceDir
            ?: throw SelfUpdateException("installedUnavailable", "无法读取当前应用安装包路径")
        return InstalledAppSnapshot(
            identity = extractIdentity(info, abis = emptySet()),
            sourceApk = File(sourcePath),
            lastUpdateTime = info.lastUpdateTime,
        )
    }

    fun inspectCandidate(apkFile: File): SelfUpdateApkIdentity {
        if (!apkFile.isFile) {
            throw SelfUpdateException("fileMissing", "安装包文件不存在：${apkFile.name}")
        }
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            packageManager.getPackageArchiveInfo(apkFile.path, PackageManager.GET_SIGNING_CERTIFICATES)
                ?.takeIf { it.signingInfo != null }
        } else {
            null
        } ?: @Suppress("DEPRECATION") packageManager.getPackageArchiveInfo(apkFile.path, PackageManager.GET_SIGNATURES)
            ?: throw SelfUpdateException("invalidApk", "无法解析 APK 清单或签名信息")
        return extractIdentity(info, abis = scanNativeAbis(apkFile))
    }

    private fun extractIdentity(info: PackageInfo, abis: Set<String>): SelfUpdateApkIdentity {
        val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && info.signingInfo != null) {
            info.signingInfo!!.apkContentsSigners.orEmpty().map { certDigest(it.toByteArray()) }.toSet()
        } else {
            @Suppress("DEPRECATION")
            info.signatures.orEmpty().map { certDigest(it.toByteArray()) }.toSet()
        }
        val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        return SelfUpdateApkIdentity(
            packageName = info.packageName,
            versionCode = versionCode,
            versionName = info.versionName,
            signers = signers,
            abis = abis,
        )
    }

    private fun scanNativeAbis(apkFile: File): Set<String> = runCatching {
        ZipFile(apkFile).use { zip ->
            val abis = HashSet<String>()
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val parts = entry.name.split('/')
                if (parts.size == 3 && parts[0] == "lib" && parts[2].endsWith(".so")) {
                    abis += parts[1]
                }
            }
            abis
        }
    }.getOrDefault(emptySet())

    private fun certDigest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
