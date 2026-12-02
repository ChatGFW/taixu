package top.wkbin.taixu.harness.compaction

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage

class HarnessSupersededReadsTest {

    private fun readCall(id: String, path: String) = ToolCall(
        id = id,
        createdAt = 1L,
        tool = HarnessTool.READ,
        args = buildJsonObject { put("path", JsonPrimitive(path)) },
        rawToolName = "read",
    )

    private fun editCall(id: String, path: String) = ToolCall(
        id = id,
        createdAt = 2L,
        tool = HarnessTool.EDIT,
        args = buildJsonObject { put("path", JsonPrimitive(path)) },
        rawToolName = "edit",
    )

    @Test
    fun `historical pass folds superseded read with stale anchors while keeping tool pairing intact`() {
        val longAnchors = (1..40).joinToString("\n") { "$it:a1b2|val line$it = $it" }
        val messages = listOf(
            UserMessage("u1", 1, "edit Foo.kt"),
            readCall("call-read-1", "/workspace/proj/src/Foo.kt"),
            ToolResult("res-read-1", 2, "call-read-1", true, longAnchors),
            editCall("call-edit-1", "src/Foo.kt"),
            ToolResult("res-edit-1", 3, "call-edit-1", true, "Edited Foo.kt"),
            UserMessage("u2", 4, "continue"),
        )

        val pruned = HarnessSupersededReads.pruneHistorical(
            messages = messages,
            workspacePath = "/workspace/proj",
            keepRecentResults = 1,
        )
        assertEquals(messages.size, pruned.size)
        val folded = pruned[2] as ToolResult
        assertTrue(folded.output.contains("历史读取已由后续修改覆盖"))
        assertTrue(folded.output.contains("#call-edit-1"))
        assertTrue(folded.output.contains("history_read(message_id=\"res-read-1\")"))
    }

    @Test
    fun `current turn stays byte identical under budget and prunes when over budget`() {
        val longAnchors = (1..80).joinToString("\n") { "$it:dead|const val ITEM_$it = \"value\"" }
        val messages = listOf(
            UserMessage("u1", 1, "refactor"),
            readCall("c1", "Foo.kt"),
            ToolResult("r1", 2, "c1", true, longAnchors),
            editCall("c2", "Foo.kt"),
            ToolResult("r2", 3, "c2", true, "ok"),
            readCall("c3", "Foo.kt"),
            ToolResult("r3", 4, "c3", true, longAnchors),
            readCall("c4", "Bar.kt"),
            ToolResult("r4", 5, "c4", true, "short"),
        )

        val untouched = HarnessSupersededReads.pruneCurrentTurnOverBudget(
            messages = messages,
            workspacePath = "",
            foldingBudgetTokens = 100_000,
        )
        assertSame(messages, untouched)

        val overBudget = HarnessSupersededReads.pruneCurrentTurnOverBudget(
            messages = messages,
            workspacePath = "",
            foldingBudgetTokens = 100,
        )
        val firstRead = overBudget[2] as ToolResult
        val latestRead = overBudget[6] as ToolResult
        assertTrue(firstRead.output.contains("#c2"))
        assertEquals(longAnchors, latestRead.output)
    }
}
