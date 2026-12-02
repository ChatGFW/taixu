package top.wkbin.taixu.harness.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GreenContractTest {

    @Test
    fun `classifies targeted tests package checks and workspace builds while rejecting fallback chains`() {
        assertEquals(GreenLevel.TARGETED_TESTS, GreenContract.classifyShellCommand("./gradlew :harness:testDebugUnitTest"))
        assertEquals(GreenLevel.TARGETED_TESTS, GreenContract.classifyShellCommand("CI=true timeout 60s pytest tests/"))
        assertEquals(GreenLevel.PACKAGE_CHECK, GreenContract.classifyShellCommand("./gradlew architectureCheck"))
        assertEquals(GreenLevel.PACKAGE_CHECK, GreenContract.classifyShellCommand("cd app && npx tsc --noEmit"))
        assertEquals(GreenLevel.WORKSPACE_BUILD, GreenContract.classifyShellCommand("./gradlew assembleDebug"))
        assertEquals(GreenLevel.NONE, GreenContract.classifyShellCommand("pytest || true"))
        assertEquals(GreenLevel.NONE, GreenContract.classifyShellCommand("ls -la"))
    }

    @Test
    fun `distinguishes verified from stale after subsequent mutation and unverified mutation`() {
        val unverified = GreenContract.evaluate(
            listOf(GreenActionFact(0, "edit-1", succeeded = true, mutatesCode = true)),
        )
        assertEquals(GreenVerificationState.UNVERIFIED_MUTATION, unverified.state)
        assertFalse(unverified.contractSatisfied)

        val stale = GreenContract.evaluate(
            listOf(
                GreenActionFact(0, "edit-1", succeeded = true, mutatesCode = true),
                GreenActionFact(1, "test-1", succeeded = true, mutatesCode = false, checkLevel = GreenLevel.TARGETED_TESTS),
                GreenActionFact(2, "edit-2", succeeded = true, mutatesCode = true),
            ),
        )
        assertEquals(GreenVerificationState.STALE_AFTER_MUTATION, stale.state)
        assertEquals("edit-2", stale.lastMutationCallId)
        assertEquals("test-1", stale.lastVerificationCallId)
        assertFalse(stale.contractSatisfied)

        val verified = GreenContract.evaluate(
            listOf(
                GreenActionFact(0, "edit-1", succeeded = true, mutatesCode = true),
                GreenActionFact(1, "build-1", succeeded = true, mutatesCode = false, checkLevel = GreenLevel.WORKSPACE_BUILD),
            ),
            requiredLevel = GreenLevel.PACKAGE_CHECK,
        )
        assertEquals(GreenVerificationState.VERIFIED, verified.state)
        assertEquals(GreenLevel.WORKSPACE_BUILD, verified.observedLevel)
        assertEquals("build-1", verified.lastVerificationCallId)
        assertTrue(verified.contractSatisfied)
    }
}
