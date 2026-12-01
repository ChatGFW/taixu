package top.wkbin.taixu.runtime.gui

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.delay
import top.wkbin.taixu.core.common.shell.ShellQuote
import top.wkbin.taixu.core.model.ExecutionMode
import top.wkbin.taixu.runtime.privilege.PrivilegeManager
/**
 * With Shizuku/Root, programmatically enable or rebind [TaiXuGuiAccessibilityService]
 * via Secure settings — no manual trip to 无障碍 settings.
 * Handles both missing entries (ADD) and "listed but unbound / 无法运行" zombie states (REBIND).
 */
class GuiAccessibilityEnabler(
    private val context: Context,
    private val privilegeManager: PrivilegeManager,
) {
    private val keeperPlan = AccessibilityKeeperPlan(
        componentPackage = context.packageName,
        componentClass = TaiXuGuiAccessibilityService::class.java.name,
    )

    /**
     * @return true if the gesture service is connected (already was, or just enabled/rebound).
     */
    suspend fun ensureEnabled(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (AccessibilityGestureBridge.isAvailable()) {
            keeperPlan.next(listedServices = null, connected = true, nowElapsedMs = now)
            return true
        }
        val info = privilegeManager.getPrivilegeInfo()
        if (info.mode == ExecutionMode.PROOT || !info.modeActive) {
            Log.d(TAG, "skip a11y auto-enable: not privileged (${info.mode})")
            return false
        }

        val read = privilegeManager.executeShellCommand("settings get secure enabled_accessibility_services")
        if (!read.success) {
            Log.w(TAG, "read enabled_accessibility_services failed: ${read.stderr}")
            return false
        }
        val currentRaw = read.stdout.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val current = if (currentRaw == "null") "" else currentRaw

        val step = keeperPlan.next(listedServices = current, connected = false, nowElapsedMs = now)
        if (step == AccessibilityKeeperPlan.Step.NONE) {
            return AccessibilityGestureBridge.isAvailable()
        }

        val ok = when (step) {
            AccessibilityKeeperPlan.Step.ADD -> writeServices(keeperPlan.withService(current), enable = true)
            AccessibilityKeeperPlan.Step.REBIND -> {
                if (!writeServices(keeperPlan.withoutService(current), enable = false)) {
                    false
                } else {
                    // 让 AccessibilityManagerService 感知摘除后再重新挂载，恢复「无法运行」僵尸绑定
                    delay(REBIND_GAP_MS)
                    val refreshedRead = privilegeManager.executeShellCommand("settings get secure enabled_accessibility_services")
                    val latest = refreshedRead.stdout.lineSequence().map { it.trim() }
                        .firstOrNull { it.isNotEmpty() && it != "null" }.orEmpty()
                    writeServices(keeperPlan.withService(latest), enable = true)
                }
            }
            AccessibilityKeeperPlan.Step.NONE -> true
        }
        if (!ok) return false

        repeat(20) {
            if (AccessibilityGestureBridge.isAvailable()) {
                keeperPlan.next(listedServices = null, connected = true, nowElapsedMs = SystemClock.elapsedRealtime())
                Log.i(TAG, "a11y gesture service connected after $step")
                return true
            }
            delay(100)
        }
        Log.w(TAG, "a11y settings written ($step) but service not connected yet")
        return AccessibilityGestureBridge.isAvailable()
    }

    private suspend fun writeServices(joined: String, enable: Boolean): Boolean {
        val putServices = privilegeManager.executeShellCommand(
            "settings put secure enabled_accessibility_services ${ShellQuote.of(joined)}",
        )
        if (!putServices.success) {
            Log.w(TAG, "a11y put services failed: ${putServices.stderr}")
            return false
        }
        if (enable) {
            val putFlag = privilegeManager.executeShellCommand("settings put secure accessibility_enabled 1")
            if (!putFlag.success) {
                Log.w(TAG, "a11y put enabled flag failed: ${putFlag.stderr}")
                return false
            }
        }
        return true
    }

    private companion object {
        const val TAG = "TaiXu-GuiA11yEnable"
        const val REBIND_GAP_MS = 1_000L
    }
}
