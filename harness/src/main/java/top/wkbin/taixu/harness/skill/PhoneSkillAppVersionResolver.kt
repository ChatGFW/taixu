package top.wkbin.taixu.harness.skill

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * 解析手机上已安装应用的真实 `versionCode`，用于判断确定性技能录制与当前应用版本之间是否发生更新漂移。
 */
fun interface PhoneAppVersionResolver {
    fun resolveVersionCode(packageName: String): Long?
}

data class AppVersionDrift(
    val packageName: String,
    val recordedVersionCode: Long,
    val currentVersionCode: Long,
) {
    fun summary(): String = "$packageName v$recordedVersionCode -> v$currentVersionCode"
}

internal fun detectAppVersionDrifts(
    apps: List<SkillAppFingerprint>,
    resolver: PhoneAppVersionResolver?,
): List<AppVersionDrift> {
    if (resolver == null || apps.isEmpty()) return emptyList()
    return apps.mapNotNull { app ->
        val recorded = app.versionCode ?: return@mapNotNull null
        val current = resolver.resolveVersionCode(app.packageName) ?: return@mapNotNull null
        if (current != recorded) {
            AppVersionDrift(
                packageName = app.packageName,
                recordedVersionCode = recorded,
                currentVersionCode = current,
            )
        } else {
            null
        }
    }
}

object PhoneAppVersionResolverRegistry {
    @Volatile
    var defaultResolver: PhoneAppVersionResolver? = null

    fun install(context: Context) {
        defaultResolver = AndroidPhoneAppVersionResolver.fromContext(context.applicationContext ?: context)
    }
}

object AndroidPhoneAppVersionResolver {
    @Suppress("DEPRECATION")
    fun fromContext(context: Context): PhoneAppVersionResolver = PhoneAppVersionResolver { packageName ->
        runCatching {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                pm.getPackageInfo(packageName, 0)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                info.versionCode.toLong()
            }
        }.getOrNull()
    }
}
