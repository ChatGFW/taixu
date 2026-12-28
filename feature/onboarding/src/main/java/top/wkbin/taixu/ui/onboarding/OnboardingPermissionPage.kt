package top.wkbin.taixu.ui.onboarding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import top.wkbin.taixu.ui.components.rememberRuntimeCompactHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import top.wkbin.taixu.ui.miuix.HorizontalDivider
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.wkbin.taixu.ui.components.RuntimeArrowPreference
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import top.wkbin.taixu.feature.onboarding.R
import top.wkbin.taixu.runtime.remote.LocalNetworkAccess
import top.wkbin.taixu.runtime.remote.needsLocalNetworkPermission
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.runtimeContentPadding
import top.wkbin.taixu.ui.components.runtimeListScrollEffects
private enum class SetupPermission(val title: Int, val description: Int, val icon: RuntimeIconName) {
    NOTIFICATION(R.string.onboarding_permission_notification, R.string.onboarding_permission_notification_hint, RuntimeIconName.Chat),
    LOCAL_NETWORK(R.string.onboarding_permission_local_network, R.string.onboarding_permission_local_network_hint, RuntimeIconName.Network),
    OVERLAY(R.string.onboarding_permission_overlay, R.string.onboarding_permission_overlay_hint, RuntimeIconName.Terminal),
    FILES(R.string.onboarding_permission_files, R.string.onboarding_permission_files_hint, RuntimeIconName.Folder),
    AUTOSTART(R.string.onboarding_permission_autostart, R.string.onboarding_permission_autostart_hint, RuntimeIconName.PowerSettingsNew),
    BATTERY(R.string.onboarding_permission_battery, R.string.onboarding_permission_battery_hint, RuntimeIconName.Battery),
}

@Composable
internal fun OnboardingPermissionPage(
    modifier: Modifier = Modifier,
    onOpenAutostartSettings: (() -> Boolean)? = null,
    onNotificationGranted: () -> Unit = {},
) {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    var statuses by remember { mutableStateOf(if (preview) emptyMap() else permissionStatuses(context)) }
    var notificationRequested by rememberSaveable { mutableStateOf(false) }
    var localNetworkRequested by rememberSaveable { mutableStateOf(false) }
    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        statuses = permissionStatuses(context)
        if (granted) onNotificationGranted()
    }
    val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        statuses = permissionStatuses(context)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (!preview) statuses = permissionStatuses(context) }
    val permissions = SetupPermission.entries.filter { permission ->
        permission != SetupPermission.LOCAL_NETWORK || preview || LocalNetworkAccess.enforcedAt(Build.VERSION.SDK_INT)
    }

    fun request(permission: SetupPermission) {
        if (permission == SetupPermission.AUTOSTART && onOpenAutostartSettings != null) {
            if (!onOpenAutostartSettings()) {
                Toast.makeText(context, R.string.onboarding_permission_unavailable, Toast.LENGTH_LONG).show()
            }
        } else if (permission == SetupPermission.NOTIFICATION && Build.VERSION.SDK_INT >= 33 &&
            !notificationRequested && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationRequested = true
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (permission == SetupPermission.LOCAL_NETWORK && context.needsLocalNetworkPermission() && !localNetworkRequested) {
            localNetworkRequested = true
            localNetworkLauncher.launch(LocalNetworkAccess.PERMISSION)
        } else {
            openPermissionSettings(context, permission)
        }
    }

    LazyColumn(
        modifier = modifier.runtimeListScrollEffects(),
        contentPadding = runtimeContentPadding(horizontal = 12.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            OnboardingPageHeading(
                title = stringResource(R.string.onboarding_permissions_title),
                description = stringResource(R.string.onboarding_permissions_description),
            )
        }
        item {
            RuntimeCard(contentPadding = PaddingValues(0.dp)) {
                permissions.forEachIndexed { index, permission ->
                    val granted = statuses[permission] == true
                    val legacyFiles = permission == SetupPermission.FILES && Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                    val status = stringResource(when {
                        permission == SetupPermission.AUTOSTART -> R.string.onboarding_permission_manual
                        legacyFiles -> R.string.onboarding_permission_files_legacy
                        granted && permission == SetupPermission.BATTERY -> R.string.onboarding_permission_battery_granted
                        granted -> R.string.onboarding_permission_granted
                        else -> R.string.onboarding_permission_optional
                    })
                    top.wkbin.taixu.ui.components.RuntimeArrowPreference(
                        title = stringResource(permission.title),
                        summary = stringResource(permission.description),
                        startAction = {
                            val iconColor = if (granted) RuntimeTheme.colorScheme.primary else RuntimeTheme.colorScheme.onSurfaceVariant
                            val tileBg = if (granted) RuntimeTheme.colorScheme.primary.copy(alpha = 0.12f)
                            else RuntimeTheme.colorScheme.surfaceContainerHigh
                            Box(
                                modifier = Modifier
                                    .padding(end = 14.dp)
                                    .size(36.dp)
                                    .squircleBackground(tileBg, 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                RuntimeIcon(permission.icon, Modifier.size(19.dp), tint = iconColor)
                            }
                        },
                        endActions = {
                            Text(
                                status,
                                Modifier.widthIn(max = 96.dp),
                                style = MiuixTheme.textStyles.footnote1,
                                color = if (granted) RuntimeTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceVariantActions,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        onClick = { request(permission) },
                        enabled = !legacyFiles,
                    )
                    if (index < permissions.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            thickness = 0.5.dp,
                            color = RuntimeTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                        )
                    }
                }
            }
        }
    }
}

/** 始终可继续，授权结果不参与导航门控。 */
@Composable
internal fun PermissionContinueActions(onContinue: () -> Unit) {
    val compactHeight = rememberRuntimeCompactHeight()
    Box(Modifier.fillMaxWidth().padding(onboardingBottomBarInsets().asPaddingValues())
        .padding(horizontal = 24.dp, vertical = if (compactHeight) 8.dp else 16.dp), contentAlignment = Alignment.Center) {
        RuntimeButton(onClick = onContinue, modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
            Text(stringResource(R.string.onboarding_permissions_continue))
        }
    }
}

private fun permissionStatuses(context: Context): Map<SetupPermission, Boolean> = mapOf(
    SetupPermission.NOTIFICATION to NotificationManagerCompat.from(context).areNotificationsEnabled(),
    SetupPermission.LOCAL_NETWORK to !context.needsLocalNetworkPermission(),
    SetupPermission.OVERLAY to Settings.canDrawOverlays(context),
    SetupPermission.FILES to (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()),
    SetupPermission.BATTERY to context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
)

private fun openPermissionSettings(context: Context, permission: SetupPermission) {
    val appUri = "package:${context.packageName}".toUri()
    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appUri)
    val intents = when (permission) {
        SetupPermission.NOTIFICATION -> listOf(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
        SetupPermission.LOCAL_NETWORK -> listOf(details)
        SetupPermission.OVERLAY -> listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, appUri))
        SetupPermission.FILES -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, appUri),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        ) else emptyList()
        SetupPermission.AUTOSTART -> emptyList()
        // 未豁免时直接请求系统授权框；已豁免后提供设置入口，避免再次请求无响应。
        SetupPermission.BATTERY -> if (context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)) {
            listOf(details, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } else listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, appUri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )
    }
    for (intent in intents + details) {
        try {
            context.startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
            // OEM 不支持此页面时尝试下一个系统入口。
        } catch (_: SecurityException) {
            // 部分系统入口只允许系统应用打开。
        }
    }
    Toast.makeText(context, R.string.onboarding_permission_unavailable, Toast.LENGTH_LONG).show()
}
