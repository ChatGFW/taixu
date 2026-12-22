package top.wkbin.taixu.harness.session

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.ProviderResponseNormalizer
import top.wkbin.taixu.harness.TurnProviderOutcome
import top.wkbin.taixu.harness.TurnRunner
import top.wkbin.taixu.harness.core.TurnOutcome
import top.wkbin.taixu.harness.runInterruptibleBySteer

class SessionSteerHubTest {

    @Test
    fun `waitOrSteer runs directly without signal and returns null immediately when already pending`() = runBlocking {
        assertEquals("ok", waitOrSteer { "ok" })

        val hub = SessionSteerHub()
        hub.notifySteerArrived("s1")
        assertTrue(hub.isPending("s1"))

        var executed = false
        val result = withContext(hub.signalFor("s1")) {
            waitOrSteer { executed = true; "late" }
        }
        assertNull(result)
        assertFalse(executed)

        hub.clearPending("s1")
        assertFalse(hub.isPending("s1"))
        val afterClear = withContext(hub.signalFor("s1")) { waitOrSteer { "done" } }
        assertEquals("done", afterClear)
    }

    @Test
    fun `waitOrSteer cancels suspended block when steer arrives mid-wait`() = runBlocking {
        val hub = SessionSteerHub()
        val deferred = async {
            withContext(hub.signalFor("s2")) {
                waitOrSteer {
                    delay(10_000L)
                    "never"
                }
            }
        }
        delay(50L)
        hub.notifySteerArrived("s2")
        assertNull(deferred.await())
    }

    @Test
    fun `registerInterruptibleCall fires callback and close unregisters safely`() {
        val hub = SessionSteerHub()
        var calls = 0
        val reg = hub.registerInterruptibleCall("s3") { calls++ }
        hub.notifySteerArrived("s3")
        assertEquals(1, calls)
        reg.close()
        hub.clearPending("s3")
        hub.notifySteerArrived("s3")
        assertEquals(1, calls)
    }

    @Test
    fun `runInterruptibleBySteer interrupts child coroutine without propagating cancellation`() = runBlocking {
        val hub = SessionSteerHub()
        val deferred = async {
            runInterruptibleBySteer(hub, "s4") {
                delay(10_000L)
                "should_not_finish"
            }
        }
        delay(50L)
        hub.notifySteerArrived("s4")
        assertNull(deferred.await())
    }

    @Test
    fun `turn runner continues cleanly on SteerInterrupted outcome`() = runBlocking {
        val runner = TurnRunner(ProviderResponseNormalizer(Json { ignoreUnknownKeys = true }))
        var persisted = false
        var consumed = 0
        val outcome = runner.run(
            toolsEnabled = true,
            callProvider = { TurnProviderOutcome.SteerInterrupted("半截内容") },
            persistAssistant = { persisted = true },
            consumeFollowUps = { consumed++; 1 },
            enforceToolLimit = { calls, _ -> calls },
            executeTools = { _, _ -> error("must not execute") },
        )
        assertFalse(persisted)
        assertEquals(1, consumed)
        assertEquals(TurnOutcome.Continue(0, toolsHadSuccess = true, followUpCount = 1), outcome)
    }
}
