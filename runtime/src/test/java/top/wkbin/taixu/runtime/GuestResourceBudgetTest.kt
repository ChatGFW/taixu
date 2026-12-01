package top.wkbin.taixu.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestResourceBudgetTest {
    @Test
    fun `scales node old space to quarter RAM snapped at 128MiB within 512 to 2048`() {
        val gb = 1024L * 1024L * 1024L
        assertEquals(512, GuestResourceRules.oldSpaceMiB(null))
        assertEquals(512, GuestResourceRules.oldSpaceMiB(2L * gb))
        assertEquals(1024, GuestResourceRules.oldSpaceMiB(4L * gb))
        assertEquals(1536, GuestResourceRules.oldSpaceMiB(6L * gb))
        assertEquals(2048, GuestResourceRules.oldSpaceMiB(8L * gb))
        assertEquals(2048, GuestResourceRules.oldSpaceMiB(16L * gb))
    }

    @Test
    fun `throttles threadpool under low ram low cores or moderate thermal status`() {
        val gb = 1024L * 1024L * 1024L
        assertFalse(GuestResourceRules.isLightweight(lowRam = false, totalMemoryBytes = 8L * gb, availableProcessors = 8, thermalStatus = 1))
        assertTrue(GuestResourceRules.isLightweight(lowRam = false, totalMemoryBytes = 8L * gb, availableProcessors = 8, thermalStatus = 2))
        assertTrue(GuestResourceRules.isLightweight(lowRam = true, totalMemoryBytes = 8L * gb, availableProcessors = 8, thermalStatus = 0))
        assertTrue(GuestResourceRules.isLightweight(lowRam = false, totalMemoryBytes = 4L * gb, availableProcessors = 8, thermalStatus = 0))

        val normalEnv = GuestResourceRules.buildEnvironmentDefaults(totalMemoryBytes = 8L * gb, lowRam = false, availableProcessors = 8, thermalStatus = 0)
        assertEquals("--max-old-space-size=2048", normalEnv["NODE_OPTIONS"])
        assertEquals("4", normalEnv["UV_THREADPOOL_SIZE"])

        val hotEnv = GuestResourceRules.buildEnvironmentDefaults(totalMemoryBytes = 8L * gb, lowRam = false, availableProcessors = 8, thermalStatus = 3)
        assertEquals("--max-old-space-size=2048", hotEnv["NODE_OPTIONS"])
        assertEquals("2", hotEnv["UV_THREADPOOL_SIZE"])
    }

    @Test
    fun `thermal policy holds lightweight during cooling window and recovers after hysteresis`() {
        val policy = GuestThermalPolicy(recoveryMs = 30_000L)
        assertFalse(policy.update(1, 1_000L))
        assertTrue(policy.update(GuestResourceRules.THERMAL_STATUS_MODERATE, 2_000L))
        // 温控刚降到 LIGHT，冷却窗口未满 30s 仍保持轻量模式
        assertTrue(policy.update(1, 3_000L))
        assertEquals(3_000L, policy.coolSinceMs)
        // 未知厂商值 (-1) 不推进冷却恢复
        assertTrue(policy.update(-1, 35_000L))
        // 重新回到正常温度值后，单调时钟已过 30s -> 解除轻量模式
        assertFalse(policy.update(1, 35_001L))
        assertEquals(null, policy.coolSinceMs)

        // 冷却途中若再次升温，冷却计时归零
        assertTrue(policy.update(GuestResourceRules.THERMAL_STATUS_MODERATE, 40_000L))
        assertTrue(policy.update(0, 41_000L))
        assertTrue(policy.update(2, 50_000L))
        assertEquals(null, policy.coolSinceMs)
        assertTrue(policy.update(0, 51_000L))
        assertFalse(policy.update(0, 81_000L))
    }
}
