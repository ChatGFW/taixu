package top.wkbin.taixu.runtime.update

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfUpdatePolicyTest {

    private val installed = SelfUpdateApkIdentity(
        packageName = "top.wkbin.taixu",
        versionCode = 100L,
        versionName = "1.12.0",
        signers = setOf("a".repeat(64)),
        abis = setOf("arm64-v8a"),
    )

    @Test
    fun validatesPackageSignerVersionAbiAndSha256() {
        val valid = SelfUpdateApkIdentity(
            packageName = "top.wkbin.taixu",
            versionCode = 101L,
            versionName = "1.13.0",
            signers = setOf("a".repeat(64)),
            abis = setOf("arm64-v8a"),
        )
        val digest = "b".repeat(64)
        SelfUpdatePolicy.validateCandidate(
            candidate = valid,
            installed = installed,
            expectedSha256 = digest.uppercase(),
            actualSha256 = digest,
        )

        assertThrows(SelfUpdateException::class.java) {
            SelfUpdatePolicy.validateCandidate(valid.copy(packageName = "com.evil.app"), installed)
        }.also { assertEquals("packageMismatch", it.code) }

        assertThrows(SelfUpdateException::class.java) {
            SelfUpdatePolicy.validateCandidate(valid.copy(signers = setOf("c".repeat(64))), installed)
        }.also { assertEquals("signatureMismatch", it.code) }

        assertThrows(SelfUpdateException::class.java) {
            SelfUpdatePolicy.validateCandidate(valid.copy(versionCode = 100L), installed)
        }.also { assertEquals("notNewer", it.code) }

        assertThrows(SelfUpdateException::class.java) {
            SelfUpdatePolicy.validateCandidate(valid.copy(abis = setOf("armeabi-v7a")), installed)
        }.also { assertEquals("unsupportedAbi", it.code) }

        assertThrows(SelfUpdateException::class.java) {
            SelfUpdatePolicy.validateCandidate(valid, installed, expectedSha256 = digest, actualSha256 = "d".repeat(64))
        }.also { assertEquals("hashMismatch", it.code) }
    }

    @Test
    fun copyAndHashDetectsTruncationAndComputesExactDigest() {
        val payload = "taixu-apk-payload-bytes".toByteArray()
        val expectedSha = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        val out = ByteArrayOutputStream()
        val actualSha = SelfUpdatePolicy.copyAndHash(ByteArrayInputStream(payload), out, payload.size.toLong())
        assertEquals(expectedSha, actualSha)
        assertTrue(payload.contentEquals(out.toByteArray()))

        assertThrows(SelfUpdateException::class.java) {
            SelfUpdatePolicy.copyAndHash(ByteArrayInputStream(payload), ByteArrayOutputStream(), payload.size + 10L)
        }.also { assertEquals("sizeMismatch", it.code) }
    }

    @Test
    fun interpretsPmOutputAndReconcilesReceipts() {
        assertEquals(true to null, SelfUpdatePolicy.interpretPmOutput("Success\n", 0))
        val incompat = SelfUpdatePolicy.interpretPmOutput("Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]", 1)
        assertFalse(incompat.first)
        assertTrue(incompat.second!!.contains("签名"))

        val hash = "e".repeat(64)
        val pending = SelfUpdatePendingRecord(
            requestId = "req-1",
            state = SelfUpdateReconcileState.PENDING,
            channel = SelfUpdateChannel.SHIZUKU,
            versionCode = 101L,
            sha256 = hash,
            signers = installed.signers,
            sizeBytes = 12345L,
        )
        val newInstalled = installed.copy(versionCode = 101L)
        assertEquals(
            SelfUpdateReconcileState.INSTALLED,
            SelfUpdatePolicy.reconcileState(pending, newInstalled, 12345L, hash, inFlight = false),
        )
        assertEquals(
            SelfUpdateReconcileState.SUPERSEDED,
            SelfUpdatePolicy.reconcileState(pending, installed.copy(versionCode = 105L), 999L, "f".repeat(64), inFlight = false),
        )
        assertEquals(
            SelfUpdateReconcileState.UNKNOWN,
            SelfUpdatePolicy.reconcileState(pending, installed, 12345L, "0".repeat(64), inFlight = false),
        )
        assertEquals(
            SelfUpdateReconcileState.INSTALLED,
            SelfUpdatePolicy.reconcileState(
                pending.copy(state = SelfUpdateReconcileState.INSTALLED, verifiedLastUpdateTime = 777L),
                newInstalled,
                12345L,
                installedHash = null,
                inFlight = false,
                lastUpdateTime = 777L,
            ),
        )
    }
}
