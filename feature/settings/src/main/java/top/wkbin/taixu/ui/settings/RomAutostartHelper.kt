package top.wkbin.taixu.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log

/**
 * 国产 ROM 后台防杀与权限页面直达引导。
 *
 * 区分自启动、后台高耗电/省电策略与后台弹出界面三类入口，附带各厂商所需的包名/应用名 extra，
 * 启动前校验 Activity 已解析且已导出，全部不可达时平滑降级到系统应用详情页。
 */
object RomAutostartHelper {

    private const val TAG = "RomAutostartHelper"

    enum class RomSettingTopic {
        AUTOSTART,
        BACKGROUND_HIGH_POWER,
        BACKGROUND_POPUP,
    }

    enum class RomBrand(val label: String) {
        XIAOMI("小米 / Redmi / POCO"),
        HUAWEI("华为"),
        HONOR("荣耀"),
        OPPO("OPPO / realme / 一加"),
        VIVO("vivo / iQOO"),
        MEIZU("魅族"),
        SAMSUNG("三星"),
        OTHER("其他"),
    }

    internal data class TargetSpec(
        val packageName: String,
        val className: String? = null,
        val action: String? = null,
        val packageExtra: String? = null,
        val labelExtra: String? = null,
    )

    /** 当前设备是否为已知需要额外后台放行的国产 ROM。 */
    fun isKnownRestrictiveRom(): Boolean = detectRom() != RomBrand.OTHER

    /** 厂商品牌的人类可读名称，用于设置页展示。 */
    fun romLabel(): String = detectRom().label

    fun detectRom(
        manufacturer: String? = Build.MANUFACTURER,
        brand: String? = Build.BRAND,
        hardware: String? = Build.HARDWARE,
    ): RomBrand {
        val m = manufacturer?.trim()?.lowercase().orEmpty()
        val b = brand?.trim()?.lowercase().orEmpty()
        val h = hardware?.trim()?.lowercase().orEmpty()
        val combined = "$m $b $h"
        return when {
            combined.contains("xiaomi") || combined.contains("redmi") ||
                combined.contains("poco") || combined.contains("miui") -> RomBrand.XIAOMI
            combined.contains("honor") || combined.contains("hihonor") ||
                combined.contains("magic") -> RomBrand.HONOR
            combined.contains("huawei") || combined.contains("emui") -> RomBrand.HUAWEI
            combined.contains("oppo") || combined.contains("realme") ||
                combined.contains("oneplus") || combined.contains("coloros") -> RomBrand.OPPO
            combined.contains("vivo") || combined.contains("iqoo") ||
                combined.contains("funtouch") || combined.contains("origin") -> RomBrand.VIVO
            combined.contains("meizu") || combined.contains("flyme") -> RomBrand.MEIZU
            combined.contains("samsung") -> RomBrand.SAMSUNG
            else -> RomBrand.OTHER
        }
    }

    /**
     * 尝试跳转到厂商自启动设置页。
     */
    fun openAutostartSettings(context: Context): Boolean =
        openTopicSettings(context, RomSettingTopic.AUTOSTART)

    /**
     * 尝试跳转到厂商后台高耗电 / 省电策略页。
     */
    fun openBackgroundHighPowerSettings(context: Context): Boolean =
        openTopicSettings(context, RomSettingTopic.BACKGROUND_HIGH_POWER)

    /**
     * 尝试跳转到厂商后台弹出界面 / 权限详情页。
     */
    fun openBackgroundPopupSettings(context: Context): Boolean =
        openTopicSettings(context, RomSettingTopic.BACKGROUND_POPUP)

    fun openTopicSettings(context: Context, topic: RomSettingTopic): Boolean {
        val brand = detectRom()
        val appLabel = runCatching {
            context.applicationInfo.loadLabel(context.packageManager).toString()
        }.getOrDefault("太墟")
        val intents = buildIntents(
            packageName = context.packageName,
            appLabel = appLabel,
            brand = brand,
            topic = topic,
        )
        for (intent in intents) {
            if (tryStartResolved(context, intent)) {
                Log.i(TAG, "成功跳转到 ${brand.label} ${topic.name} 设置页: ${intent.component ?: intent.action}")
                return true
            }
        }
        val fallback = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return tryStartResolved(context, fallback)
    }

    internal fun targetSpecs(brand: RomBrand, topic: RomSettingTopic): List<TargetSpec> = when (brand) {
        RomBrand.XIAOMI -> when (topic) {
            RomSettingTopic.AUTOSTART -> listOf(
                TargetSpec("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                TargetSpec("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity", packageExtra = "extra_pkgname"),
                TargetSpec("com.miui.securitycenter", "com.miui.powercenter.PowerSettings"),
            )
            RomSettingTopic.BACKGROUND_HIGH_POWER -> listOf(
                TargetSpec(
                    packageName = "com.miui.powerkeeper",
                    className = "com.miui.powerkeeper.ui.HiddenAppsConfigActivity",
                    packageExtra = "package_name",
                    labelExtra = "package_label",
                ),
                TargetSpec("com.miui.securitycenter", "com.miui.powercenter.PowerSettings"),
            )
            RomSettingTopic.BACKGROUND_POPUP -> listOf(
                TargetSpec("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity", packageExtra = "extra_pkgname"),
                TargetSpec("com.miui.securitycenter", "com.miui.permcenter.permissions.AppPermissionsEditorActivity", packageExtra = "extra_pkgname"),
            )
        }
        RomBrand.VIVO -> when (topic) {
            RomSettingTopic.AUTOSTART -> listOf(
                TargetSpec("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                TargetSpec("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                TargetSpec("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            )
            RomSettingTopic.BACKGROUND_HIGH_POWER -> listOf(
                TargetSpec("com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"),
                TargetSpec("com.iqoo.powersaving", "com.iqoo.powersaving.PowerSavingManagerActivity"),
            )
            RomSettingTopic.BACKGROUND_POPUP -> listOf(
                TargetSpec("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.SoftPermissionDetailActivity", packageExtra = "packagename"),
                TargetSpec("com.vivo.permissionmanager", action = "permission.intent.action.softPermissionDetail", packageExtra = "packagename"),
                TargetSpec("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.PurviewTabActivity"),
            )
        }
        RomBrand.HUAWEI -> when (topic) {
            RomSettingTopic.AUTOSTART,
            RomSettingTopic.BACKGROUND_HIGH_POWER -> listOf(
                TargetSpec("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                TargetSpec("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"),
                TargetSpec("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            )
            RomSettingTopic.BACKGROUND_POPUP -> emptyList()
        }
        RomBrand.HONOR -> when (topic) {
            RomSettingTopic.AUTOSTART,
            RomSettingTopic.BACKGROUND_HIGH_POWER -> listOf(
                TargetSpec("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                TargetSpec("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            )
            RomSettingTopic.BACKGROUND_POPUP -> emptyList()
        }
        RomBrand.OPPO -> when (topic) {
            RomSettingTopic.AUTOSTART -> listOf(
                TargetSpec("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                TargetSpec("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
                TargetSpec("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            )
            RomSettingTopic.BACKGROUND_HIGH_POWER,
            RomSettingTopic.BACKGROUND_POPUP -> emptyList()
        }
        RomBrand.MEIZU -> when (topic) {
            RomSettingTopic.AUTOSTART,
            RomSettingTopic.BACKGROUND_HIGH_POWER -> listOf(
                TargetSpec("com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"),
                TargetSpec("com.meizu.safe", "com.meizu.safe.security.AppSecActivity"),
            )
            RomSettingTopic.BACKGROUND_POPUP -> emptyList()
        }
        RomBrand.SAMSUNG,
        RomBrand.OTHER -> emptyList()
    }

    fun buildIntents(
        packageName: String,
        appLabel: String,
        brand: RomBrand,
        topic: RomSettingTopic,
    ): List<Intent> = targetSpecs(brand, topic).map { spec ->
        Intent().apply {
            if (spec.className != null) {
                component = ComponentName(spec.packageName, spec.className)
            } else if (spec.action != null) {
                setPackage(spec.packageName)
                action = spec.action
            }
            spec.packageExtra?.let { putExtra(it, packageName) }
            spec.labelExtra?.let { putExtra(it, appLabel) }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun tryStartResolved(context: Context, intent: Intent): Boolean {
        val resolved = runCatching {
            context.packageManager.resolveActivity(intent, 0)
        }.getOrNull() ?: return false
        if (resolved.activityInfo?.exported == false) return false
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrElse {
            Log.w(TAG, "跳转失败: ${intent.component ?: intent.action}", it)
            false
        }
    }
}
