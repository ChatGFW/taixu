package top.wkbin.taixu.runtime.diagnostics

import java.io.File
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticsEvidenceStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `sanitize drops arbitrary user text coerces unknown errorType and validates stages`() {
        val dir = tempFolder.newFolder("evidence_sanitize")
        val store = DiagnosticsEvidenceStore(dir)

        store.append(
            EvidenceKind.APP_ERRORS,
            fields = mapOf(
                "source" to "runtime",
                "errorType" to "WeirdCustomException",
                "stack" to """
                    User prompt secret password=12345
                    at top.wkbin.taixu.runtime.Foo.run(Foo.kt:42)
                    at com.evil.Leak.leak(Leak.kt:9)
                    java.lang.IllegalStateException.check(Preconditions.java:10)
                """.trimIndent(),
            ),
            at = 1_000L,
        )

        val entries = store.read(EvidenceKind.APP_ERRORS)
        assertEquals(1, entries.size)
        val row = entries.single()
        assertEquals("runtime", row["source"]!!.jsonPrimitive.contentOrNull)
        assertEquals("OtherError", row["errorType"]!!.jsonPrimitive.contentOrNull)
        val stack = row["stack"]!!.jsonPrimitive.contentOrNull!!
        assertTrue(stack.contains("top.wkbin.taixu.runtime.Foo.run(Foo.kt:42)"))
        assertTrue(stack.contains("java.lang.IllegalStateException.check(Preconditions.java:10)"))
        assertFalse(stack.contains("secret"))
        assertFalse(stack.contains("com.evil"))

        // Invalid source or stage is rejected
        assertThrows(IllegalArgumentException::class.java) {
            store.append(EvidenceKind.APP_ERRORS, mapOf("source" to "unknown_src"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            store.append(EvidenceKind.RUNTIME_STAGES, mapOf("stage" to "invalid_stage", "backend" to "proot"))
        }

        store.append(
            EvidenceKind.RUNTIME_STAGES,
            mapOf("stage" to "starting", "backend" to "proot", "code" to 0),
            at = 2_000L,
        )
        val stageRow = store.read(EvidenceKind.RUNTIME_STAGES).single()
        assertEquals("starting", stageRow["stage"]!!.jsonPrimitive.contentOrNull)
        assertEquals("proot", stageRow["backend"]!!.jsonPrimitive.contentOrNull)
        assertEquals(0, stageRow["code"]!!.jsonPrimitive.intOrNull)
    }

    @Test
    fun `ring buffer enforces MAX_ENTRIES heals corrupt files and rejects oversized reads`() {
        val dir = tempFolder.newFolder("evidence_ring")
        val store = DiagnosticsEvidenceStore(dir)

        // Corrupt file self-heals on next append
        File(dir, EvidenceKind.RUNTIME_STAGES.fileName).writeText("{corrupt json")
        for (i in 1..45) {
            store.append(
                EvidenceKind.RUNTIME_STAGES,
                mapOf("stage" to "running", "backend" to "shizuku", "code" to i),
                at = i.toLong(),
            )
        }
        val retained = store.read(EvidenceKind.RUNTIME_STAGES)
        assertEquals(DiagnosticsEvidenceStore.MAX_ENTRIES, retained.size)
        assertEquals(6, retained.first()["code"]!!.jsonPrimitive.intOrNull)
        assertEquals(45, retained.last()["code"]!!.jsonPrimitive.intOrNull)

        // Oversized file > 24 KiB fails read safely
        File(dir, EvidenceKind.APP_ERRORS.fileName).writeText("x".repeat(DiagnosticsEvidenceStore.MAX_FILE_BYTES + 1))
        val err = assertThrows(IllegalStateException::class.java) {
            store.read(EvidenceKind.APP_ERRORS)
        }
        assertEquals("evidence_oversized", err.message)
    }
}
