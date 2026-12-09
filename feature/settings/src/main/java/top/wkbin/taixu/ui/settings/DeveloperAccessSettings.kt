package top.wkbin.taixu.ui.settings

import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.wkbin.taixu.core.datastore.ContainerBackendPreferences
import top.wkbin.taixu.core.datastore.RemoteServerRepository
import top.wkbin.taixu.core.tools.InstalledPluginCatalog
import top.wkbin.taixu.feature.settings.R
import top.wkbin.taixu.runtime.LinuxRuntime
import top.wkbin.taixu.runtime.bridge.FullAccessGrant
import top.wkbin.taixu.runtime.bridge.HostAccessScope
import top.wkbin.taixu.runtime.bridge.SandboxCredentialStore
import top.wkbin.taixu.runtime.tawcroot.TawcrootAvailability
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeTextButton
@Composable
internal fun DeveloperAccessSettings(developer: Boolean, change: (Boolean) -> Unit, onOpenDeveloper: () -> Unit, hostControls: Boolean = true) {
    ToggleRow(icon = RuntimeIconName.Bug, title = stringResource(R.string.host_access_developer),
        subtitle = stringResource(R.string.host_access_developer_detail), checked = developer, change = change)
    if (developer) {
        SettingsRow(icon = RuntimeIconName.Terminal, title = "开发者控制台", subtitle = "实时查看 PRoot 进程与命令追踪",
            onClick = onOpenDeveloper)
        ContainerBackendToggle()
        TawcrootBackendToggle()
        if (hostControls) HostAccessSettings()
    }
}

/**
 * 实验性容器后端开关。默认关 → ROOT 仍走 PRoot；打开后 ROOT 模式整链切到 Droidspaces 容器。
 * 刻意不做成安全边界，见 docs/ADR_SANDBOX_BACKEND.md 附录 A。
 */
@Composable
private fun ContainerBackendToggle() {
    val preferences = koinInject<ContainerBackendPreferences>()
    val enabled by preferences.enabled.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    ToggleRow(
        icon = RuntimeIconName.Storage,
        title = "容器后端（Droidspaces，实验）",
        subtitle = if (enabled) {
            "已开启：ROOT 模式改走 Droidspaces 容器。容器内为真 root，且按上游说明其可能触达宿主"
        } else {
            "默认关闭：ROOT 模式仍走 PRoot，行为与升级前一致"
        },
        checked = enabled,
        change = { value -> scope.launch { preferences.setEnabled(value) } },
    )
}

/**
 * 可选 tawcroot 无 ptrace 执行引擎开关（seccomp + SIGSYS）。默认关 → 使用稳定 PRoot；
 * 不支持的条件（如 QEMU/API<29/单文件挂载）自动无缝回退 PRoot。
 */
@Composable
private fun TawcrootBackendToggle() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val preferences = koinInject<ContainerBackendPreferences>()
    val enabled by preferences.tawcrootEnabled.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    val nativeDir = context.applicationInfo?.nativeLibraryDir
    val ready = remember(nativeDir) { TawcrootAvailability.check(nativeDir) == TawcrootAvailability.Status.READY }
    val summary = remember(nativeDir, enabled) {
        if (!ready) TawcrootAvailability.statusSummary(nativeDir)
        else if (enabled) "已开启：非 ROOT 沙箱优先走 seccomp+SIGSYS（libtawcroot.so），不支持命令自动回退 PRoot"
        else "默认关闭：使用传统 ptrace PRoot；开启后免 ptrace 提速 npm/pip/git 编译（实验）"
    }
    ToggleRow(
        icon = RuntimeIconName.Cpu,
        title = "tawcroot 无 ptrace 加速（实验）",
        subtitle = summary,
        checked = enabled && ready,
        enabled = ready,
        change = { value -> scope.launch { preferences.setTawcrootEnabled(value) } },
    )
}

private data class HostAccessTarget(val scope: HostAccessScope, val label: String)

@Composable
private fun HostAccessSettings() {
    val grant = koinInject<FullAccessGrant>()
    val runtime = koinInject<LinuxRuntime>()
    val catalog = koinInject<InstalledPluginCatalog>()
    val servers = koinInject<RemoteServerRepository>()
    val remote by servers.activeId.collectAsStateWithLifecycle()
    val distro by runtime.activeDistroId.collectAsStateWithLifecycle()
    val packages by catalog.installed.collectAsStateWithLifecycle()
    val consents by grant.consents.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf<HostAccessTarget?>(null) }
    if (remote != null || distro.isBlank()) return
    val targets = listOf(HostAccessTarget(HostAccessScope(distro), stringResource(R.string.host_access_sandbox))) +
        packages.filter { it.distroId == distro }.map {
            HostAccessTarget(HostAccessScope(distro, it.manifest.plugin!!.id, it.manifest.version), it.manifest.name.take(128))
        }
    for (target in targets) {
        SettingsRow(icon = RuntimeIconName.Admin, title = target.label,
            subtitle = stringResource(R.string.host_access_target, distro, target.scope.pluginId, target.scope.version),
            onClick = { pending = target })
    }
    pending?.let { target ->
        val current = targets.any { it == target } && runtime.activeDistroId.value == target.scope.distroId && servers.activeId.value == null
        val allowed = SandboxCredentialStore.SHELL_ACTION in grant.snapshot(target.scope).actions
        RuntimeAlertDialog(onDismissRequest = { pending = null },
            title = { Text(stringResource(R.string.host_access_title)) },
            text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.host_access_confirmation, target.label, target.scope.distroId,
                    target.scope.pluginId, target.scope.version))
            } },
            confirmButton = {
                RuntimeTextButton(enabled = current, onClick = {
                    if (current) { if (allowed) grant.revoke(target.scope) else grant.allow(target.scope) }
                    pending = null
                }) { Text(stringResource(if (allowed) R.string.host_access_revoke else R.string.host_access_allow)) }
            },
            dismissButton = { RuntimeTextButton(onClick = { pending = null }) { Text(stringResource(R.string.host_access_cancel)) } },
        )
    }
}
