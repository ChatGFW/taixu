package top.wkbin.taixu.harness.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SupersededReadPrunerTest {

    @Test
    fun `successful write or edit supersedes earlier reads of same normalized path`() {
        val steps = listOf(
            FileOperationStep(1, "c1", "r1", FileStepKind.READ, "src/Main.kt", succeeded = true),
            FileOperationStep(2, "c2", "r2", FileStepKind.READ, "src/Other.kt", succeeded = true),
            FileOperationStep(3, "c3", "r3", FileStepKind.EDIT, "src/Main.kt", succeeded = true),
            FileOperationStep(4, "c4", "r4", FileStepKind.READ, "src/Main.kt", succeeded = true),
        )
        val superseded = SupersededReadPruner.findSupersededReads(steps)
        assertEquals(mapOf("r1" to "c3"), superseded)
    }

    @Test
    fun `failed mutation or protected read never prunes earlier read`() {
        val steps = listOf(
            FileOperationStep(1, "c1", "r1", FileStepKind.READ, "src/Main.kt", succeeded = true),
            FileOperationStep(2, "c2", "r2", FileStepKind.EDIT, "src/Main.kt", succeeded = false),
            FileOperationStep(3, "c3", "r3", FileStepKind.READ, "src/App.kt", succeeded = true),
            FileOperationStep(4, "c4", "r4", FileStepKind.WRITE, "src/App.kt", succeeded = true),
        )
        val superseded = SupersededReadPruner.findSupersededReads(steps, protectedResultIds = setOf("r3"))
        assertTrue(superseded.isEmpty())
    }

    @Test
    fun `normalizes workspace prefixes and dot segments`() {
        assertEquals(
            "app/src/Main.kt",
            SupersededReadPruner.normalizeWorkspacePath("/workspace/demo/./app/foo/../src/Main.kt", "/workspace/demo"),
        )
        assertEquals(
            "demo/src/Main.kt",
            SupersededReadPruner.normalizeWorkspacePath("/workspace/demo/src/Main.kt"),
        )
    }
}
