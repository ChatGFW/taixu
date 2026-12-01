package top.wkbin.taixu.runtime.gui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityKeeperPlanTest {
    private val pkg = "top.wkbin.taixu"
    private val cls = "top.wkbin.taixu.runtime.gui.TaiXuGuiAccessibilityService"

    @Test
    fun `adds missing service and rebinds after unbound timeout with backoff and stable reset`() {
        val plan = AccessibilityKeeperPlan(pkg, cls, unboundTimeoutMs = 3_000L, stableResetMs = 60_000L)

        // 不在列表中 -> 立即 ADD（退避 5s）
        assertEquals(AccessibilityKeeperPlan.Step.ADD, plan.next("com.other/.Svc", connected = false, nowElapsedMs = 1_000L))
        // 退避期内不重复写入
        assertEquals(AccessibilityKeeperPlan.Step.NONE, plan.next("com.other/.Svc", connected = false, nowElapsedMs = 3_000L))

        // 已列在设置里，但 1_000ms 内仍未绑定 -> 继续等待系统绑定
        assertEquals(
            AccessibilityKeeperPlan.Step.NONE,
            plan.next("com.other/.Svc:$pkg/$cls", connected = false, nowElapsedMs = 7_000L),
        )
        // 超过 3_000ms 仍未绑定 -> 判定为系统僵尸态，触发 REBIND（第 2 次写入退避 10s）
        assertEquals(
            AccessibilityKeeperPlan.Step.REBIND,
            plan.next("com.other/.Svc:$pkg/$cls", connected = false, nowElapsedMs = 10_500L),
        )
        // 10s 退避期内阻断重复写
        assertEquals(
            AccessibilityKeeperPlan.Step.NONE,
            plan.next("com.other/.Svc:$pkg/$cls", connected = false, nowElapsedMs = 18_000L),
        )

        // 成功连通并稳定保持 >= 60s -> 退避重置
        assertEquals(AccessibilityKeeperPlan.Step.NONE, plan.next(null, connected = true, nowElapsedMs = 20_000L))
        assertEquals(AccessibilityKeeperPlan.Step.NONE, plan.next(null, connected = true, nowElapsedMs = 81_000L))

        // 重置后再次丢失能立即 ADD（不再被旧 10s+ 退避阻塞）
        assertEquals(AccessibilityKeeperPlan.Step.ADD, plan.next("com.other/.Svc", connected = false, nowElapsedMs = 82_000L))
    }

    @Test
    fun `preserves third party entries across full and shorthand component names`() {
        val plan = AccessibilityKeeperPlan(pkg, cls)
        val shorthand = "com.other/.A:$pkg/.runtime.gui.TaiXuGuiAccessibilityService:com.third/x.Y"
        assertTrue(plan.isListed(shorthand))
        assertEquals(shorthand, plan.withService(shorthand))
        assertEquals("com.other/.A:com.third/x.Y", plan.withoutService(shorthand))
        assertFalse(plan.isListed("com.other/.A:com.third/x.Y"))
        assertEquals("com.other/.A:$pkg/$cls", plan.withService("com.other/.A"))
    }
}
