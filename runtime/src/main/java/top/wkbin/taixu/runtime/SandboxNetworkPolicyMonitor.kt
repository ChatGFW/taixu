package top.wkbin.taixu.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import top.wkbin.taixu.core.common.logging.AppLogger

/**
 * 系统网络封锁状态跟踪器（纯 Kotlin，可直接在 JVM 单测，净室移植自 dsh-Go NetworkAccess）：
 * - 通过令牌隔离已注销旧回调的迟到事件；
 * - 仅在封锁状态实际翻转时生成日志，区分前后台场景，避免后台 Doze/省流量限制导致的沙箱联网失败无迹可寻。
 */
internal class NetworkBlockTracker {
    class WatchToken

    private var activeWatch: WatchToken? = null
    private var blocked = false
    private var blockedSinceMs: Long? = null

    @Synchronized
    fun isBlocked(): Boolean = blocked

    @Synchronized
    fun blockedSince(): Long? = blockedSinceMs

    @Synchronized
    fun startWatch(): WatchToken = WatchToken().also {
        activeWatch = it
        blocked = false
    }

    @Synchronized
    fun onBlockedStatus(
        token: WatchToken,
        nowBlocked: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): String? {
        if (activeWatch !== token || nowBlocked == blocked) return null
        blocked = nowBlocked
        if (nowBlocked) blockedSinceMs = nowMs
        return if (nowBlocked) {
            "[taixu] 系统已限制本应用网络访问（Doze/省流量/后台链），沙箱联网请求将暂不可达"
        } else {
            "[taixu] 系统已解除本应用网络访问限制"
        }
    }

    @Synchronized
    fun stopWatch(token: WatchToken) {
        if (activeWatch !== token) return
        activeWatch = null
        blocked = false
    }

    companion object {
        // ConnectivityManager.RESTRICT_BACKGROUND_STATUS_*
        private const val DATA_SAVER_DISABLED = 1
        private const val DATA_SAVER_WHITELISTED = 2
        private const val DATA_SAVER_ENABLED = 3

        fun formatPolicySnapshot(
            batteryOptimizationExempt: Boolean,
            restrictBackgroundStatus: Int,
            notificationsEnabled: Boolean,
        ): String {
            val dataSaver = when (restrictBackgroundStatus) {
                DATA_SAVER_DISABLED -> "off"
                DATA_SAVER_WHITELISTED -> "on(exempt)"
                DATA_SAVER_ENABLED -> "on"
                else -> "unknown($restrictBackgroundStatus)"
            }
            return "[taixu] background policy: batteryExempt=$batteryOptimizationExempt, " +
                "dataSaver=$dataSaver, notifications=$notificationsEnabled"
        }
    }
}

/**
 * 监听系统默认网络切换与 UID 防火墙封锁状态：
 * - 在后台服务启停时记录一次电池优化/省流量/通知策略快照；
 * - 捕获 `onBlockedStatusChanged` 并实时暴露 [isNetworkBlocked]；
 * - 在网络链路切换（`onLinkPropertiesChanged`）时自动刷新已安装发行版的 `/etc/resolv.conf`。
 */
class SandboxNetworkPolicyMonitor(
    private val context: Context,
    private val pathManager: RuntimePathManager,
    private val logger: AppLogger,
) {
    private val tracker = NetworkBlockTracker()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _isNetworkBlocked = MutableStateFlow(false)
    val isNetworkBlocked: StateFlow<Boolean> = _isNetworkBlocked.asStateFlow()

    private class Registration(
        val token: NetworkBlockTracker.WatchToken,
        val callback: ConnectivityManager.NetworkCallback,
    )

    private val active = AtomicReference<Registration?>(null)

    fun start() {
        if (active.get() != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        logPolicySnapshot(cm)

        val token = tracker.startWatch()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                _isNetworkBlocked.value = blocked
                tracker.onBlockedStatus(token, blocked)?.let(logger::w)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                ioScope.launch {
                    syncInstalledDistroDns()
                }
            }
        }
        val reg = Registration(token, callback)
        if (!active.compareAndSet(null, reg)) {
            tracker.stopWatch(token)
            return
        }
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
        }.onFailure { error ->
            active.compareAndSet(reg, null)
            tracker.stopWatch(token)
            logger.w("[taixu] 注册默认网络状态监听失败", error)
        }
    }

    fun stop() {
        val reg = active.getAndSet(null) ?: return
        tracker.stopWatch(reg.token)
        _isNetworkBlocked.value = false
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(reg.callback) }
    }

    private fun logPolicySnapshot(cm: ConnectivityManager) {
        val batteryExempt = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)
        val restrictStatus = runCatching { cm.restrictBackgroundStatus }.getOrDefault(-1)
        val notifications = runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(false)
        logger.i(NetworkBlockTracker.formatPolicySnapshot(batteryExempt, restrictStatus, notifications))
    }

    private fun syncInstalledDistroDns() {
        val distros = pathManager.listInstalledDistroIds()
        for (distroId in distros) {
            val etcDir = File(pathManager.rootfsDir(distroId), "etc")
            SandboxDnsSync.sync(
                etcDir = etcDir,
                context = context,
                source = DnsSyncSource.NETWORK,
                logger = logger,
            )
        }
    }
}
