package top.wkbin.taixu.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxNetworkPolicyMonitorTest {
    @Test
    fun `emits block and unblock logs once per transition and ignores stale watch tokens`() {
        val tracker = NetworkBlockTracker()
        val firstToken = tracker.startWatch()

        // 首次未阻塞上报不产出噪音
        assertNull(tracker.onBlockedStatus(firstToken, nowBlocked = false, nowMs = 1_000L))
        // 首次阻塞触发日志并记录时间
        val blockedMsg = tracker.onBlockedStatus(firstToken, nowBlocked = true, nowMs = 2_000L)
        assertNotNull(blockedMsg)
        assertTrue(blockedMsg!!.contains("已限制"))
        assertTrue(tracker.isBlocked())
        assertEquals(2_000L, tracker.blockedSince())

        // 重复阻塞状态不重复刷屏
        assertNull(tracker.onBlockedStatus(firstToken, nowBlocked = true, nowMs = 3_000L))

        // 停止监听并开启新一轮后，旧 token 的迟到回调被忽略
        val secondToken = tracker.startWatch()
        assertFalse(tracker.isBlocked())
        assertNull(tracker.onBlockedStatus(firstToken, nowBlocked = true, nowMs = 4_000L))

        // 新 token 触发阻塞后再恢复
        assertNotNull(tracker.onBlockedStatus(secondToken, nowBlocked = true, nowMs = 5_000L))
        val liftedMsg = tracker.onBlockedStatus(secondToken, nowBlocked = false, nowMs = 6_000L)
        assertNotNull(liftedMsg)
        assertTrue(liftedMsg!!.contains("已解除"))
        tracker.stopWatch(secondToken)
        assertFalse(tracker.isBlocked())
    }

    @Test
    fun `formats readable background policy snapshot`() {
        assertEquals(
            "[taixu] background policy: batteryExempt=true, dataSaver=on(exempt), notifications=true",
            NetworkBlockTracker.formatPolicySnapshot(
                batteryOptimizationExempt = true,
                restrictBackgroundStatus = 2,
                notificationsEnabled = true,
            ),
        )
        assertEquals(
            "[taixu] background policy: batteryExempt=false, dataSaver=on, notifications=false",
            NetworkBlockTracker.formatPolicySnapshot(
                batteryOptimizationExempt = false,
                restrictBackgroundStatus = 3,
                notificationsEnabled = false,
            ),
        )
    }
}
