package top.wkbin.taixu.harness.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import top.wkbin.taixu.core.database.HarnessEntryHeader
import top.wkbin.taixu.core.database.HarnessLaneEntity
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.UserMessage

class MessageVariantProjectionTest {

    private fun header(
        seq: Long,
        id: String,
        parent: String?,
        type: String,
        custom: String?,
        entryType: String = "message",
    ) = HarnessEntryHeader(
        sequence = seq,
        id = id,
        parentId = parent,
        createdAt = seq,
        entryType = entryType,
        customType = custom,
    )

    private fun lane(name: String, leafId: String?) = HarnessLaneEntity(
        sessionId = "s",
        name = name,
        leafId = leafId,
        updatedAt = 0L,
    )

    @Test
    fun `assistant siblings under one user message form answer variants`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "a1", "u1", "message", "assistant"),
            header(3, "a2", "u1", "message", "assistant"),
        )
        val messages = listOf(
            UserMessage("u1", 1, "hi"),
            AssistantText("a1", 2, "first"),
        )
        val map = MessageVariantProjection.switchers(headers, messages)
        val switcher = map["a1"]!!
        assertEquals(2, switcher.count)
        assertEquals(1, switcher.index)
        assertNull(switcher.prevRootId)
        assertEquals("a2", switcher.nextRootId)

        val activeSecond = MessageVariantProjection.switchers(
            headers,
            listOf(UserMessage("u1", 1, "hi"), AssistantText("a2", 3, "second")),
        )
        assertEquals(2, activeSecond["a2"]!!.index)
        assertEquals("a1", activeSecond["a2"]!!.prevRootId)
    }

    @Test
    fun `recall entry between user message and first answer keeps variants grouped`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "recall1", "u1", "recall_context", "recall", entryType = "recall_context"),
            header(3, "a0", "recall1", "message", "assistant"),
            header(4, "a1", "u1", "message", "assistant"),
        )
        val messages = listOf(
            UserMessage("u1", 1, "hi"),
            AssistantText("a0", 3, "first"),
        )
        val switcher = MessageVariantProjection.switchers(headers, messages)["a0"]!!
        assertEquals(2, switcher.count)
        assertEquals(1, switcher.index)
        assertEquals("a1", switcher.nextRootId)
        assertEquals("a0", MessageVariantProjection.latestLeaf("a0", headers))
        assertEquals("a1", MessageVariantProjection.latestLeaf("a1", headers))
    }

    @Test
    fun `edited user message siblings form user message variants`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "u2", null, "message", "user"),
            header(3, "a2", "u2", "message", "assistant"),
        )
        val messages = listOf(
            UserMessage("u2", 2, "edited"),
            AssistantText("a2", 3, "reply"),
        )
        val switcher = MessageVariantProjection.switchers(headers, messages)["u2"]!!
        assertEquals(2, switcher.count)
        assertEquals(2, switcher.index)
        assertEquals("u1", switcher.prevRootId)
        assertNull(switcher.nextRootId)
        assertEquals("a2", MessageVariantProjection.latestLeaf("u2", headers))
        assertEquals("u1", MessageVariantProjection.latestLeaf("u1", headers))
    }

    @Test
    fun `single attempt yields no switcher`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "a1", "u1", "message", "assistant"),
        )
        val map = MessageVariantProjection.switchers(
            headers,
            listOf(UserMessage("u1", 1, "hi"), AssistantText("a1", 2, "only")),
        )
        assertEquals(0, map.size)
    }

    @Test
    fun `subagent lane entries are excluded from main line variants and target leaves`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "a1", "u1", "message", "assistant"),
            header(3, "a2", "u1", "message", "assistant"),
            header(4, "sub1", "u1", "message", "assistant"),
        )
        val excluded = setOf("sub1")
        val messages = listOf(UserMessage("u1", 1, "hi"), AssistantText("a1", 2, "first"))
        val switcher = MessageVariantProjection.switchers(headers, messages, excluded)["a1"]!!
        assertEquals(2, switcher.count)
        assertEquals("a2", switcher.nextRootId)
        assertNull(MessageVariantProjection.latestLeaf("sub1", headers, excluded))
        assertEquals("a2", MessageVariantProjection.latestLeaf("u1", headers, excluded))
    }

    @Test
    fun `cycle in headers does not overflow and latestLeaf keeps max sequence`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "a1", "u1", "message", "assistant"),
            header(3, "a2", "a1", "message", "assistant"),
        ).map { if (it.id == "a1") it.copy(parentId = "a2") else it }
        assertEquals("a2", MessageVariantProjection.latestLeaf("a1", headers))
    }

    @Test
    fun `pure tool call answer keeps answer variant entry`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "t1", "u1", "message", "tool_call"),
            header(3, "t2", "u1", "message", "tool_call"),
        )
        val tool = HarnessTool.values().first()
        val messages = listOf(UserMessage("u1", 1, "run"), ToolCall("t1", 2, tool))
        val switcher = MessageVariantProjection.switchers(headers, messages)["t1"]!!
        assertEquals(2, switcher.count)
        assertEquals(1, switcher.index)
        assertEquals("t2", switcher.nextRootId)
    }

    @Test
    fun `control entries between anchor and tool call roots are traversed`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "c1", "u1", "custom", "compaction", entryType = "compaction"),
            header(3, "a1", "c1", "message", "assistant"),
            header(4, "a2", "u1", "message", "assistant"),
        )
        val messages = listOf(UserMessage("u1", 1, "hi"), AssistantText("a1", 3, "first"))
        val switcher = MessageVariantProjection.switchers(headers, messages)["a1"]!!
        assertEquals(2, switcher.count)
        assertEquals("a2", switcher.nextRootId)
    }
    @Test
    fun `subagent under previous answer does not hide answer variant after switching`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "a1", "u1", "message", "assistant"),
            header(3, "sub_u1", "a1", "message", "user"),
            header(4, "sub_a1", "sub_u1", "message", "assistant"),
            header(5, "a2", "u1", "message", "assistant"),
        )
        val lanes = listOf(lane(SessionTreeStore.MAIN_LANE, "a2"), lane("subagent:1", "sub_a1"))
        val excluded = MessageVariantProjection.foreignLaneEntryIds(headers, lanes)
        assertEquals(setOf("sub_u1", "sub_a1"), excluded)
        val messages = listOf(UserMessage("u1", 1, "hi"), AssistantText("a2", 5, "second"))
        val switcher = MessageVariantProjection.switchers(headers, messages, excluded)["a2"]!!
        assertEquals(2, switcher.count)
        assertEquals("a1", switcher.prevRootId)
        assertEquals("a1", MessageVariantProjection.latestLeaf("a1", headers, excluded))
        assertEquals("a2", MessageVariantProjection.latestLeaf("a2", headers, excluded))
        assertNull(MessageVariantProjection.latestLeaf("sub_a1", headers, excluded))
    }

    @Test
    fun `subagent under old edited user does not hide user variant`() {
        val headers = listOf(
            header(1, "u0", null, "message", "user"),
            header(2, "a0", "u0", "message", "assistant"),
            header(3, "u1", "a0", "message", "user"),
            header(4, "a1", "u1", "message", "assistant"),
            header(5, "sub_u1", "a1", "message", "user"),
            header(6, "sub_a1", "sub_u1", "message", "assistant"),
            header(7, "u1_new", "a0", "message", "user"),
        )
        val lanes = listOf(lane(SessionTreeStore.MAIN_LANE, "u1_new"), lane("subagent:1", "sub_a1"))
        val excluded = MessageVariantProjection.foreignLaneEntryIds(headers, lanes)
        assertEquals(setOf("sub_u1", "sub_a1"), excluded)
        val messages = listOf(UserMessage("u1_new", 7, "edited"))
        val switcher = MessageVariantProjection.switchers(headers, messages, excluded)["u1_new"]!!
        assertEquals(2, switcher.count)
        assertEquals("u1", switcher.prevRootId)
        assertEquals("a1", MessageVariantProjection.latestLeaf("u1", headers, excluded))
        assertNull(MessageVariantProjection.latestLeaf("sub_a1", headers, excluded))
    }

    @Test
    fun `fork parent with mainline sibling child is preserved`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "a1", "u1", "message", "assistant"),
            header(3, "call", "a1", "message", "tool_call"),
            header(4, "result", "call", "message", "tool_result"),
            header(5, "sub_u1", "call", "message", "user"),
            header(6, "sub_a1", "sub_u1", "message", "assistant"),
        )
        val lanes = listOf(lane(SessionTreeStore.MAIN_LANE, "result"), lane("subagent:1", "sub_a1"))
        val excluded = MessageVariantProjection.foreignLaneEntryIds(headers, lanes)
        assertEquals(setOf("sub_u1", "sub_a1"), excluded)
        assertEquals("result", MessageVariantProjection.latestLeaf("call", headers, excluded))
    }

    @Test
    fun `control events are traversed to answer roots`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "ev1", "u1", "message", "capability_event"),
            header(3, "ev2", "ev1", "message", "model_switch"),
            header(4, "ev3", "ev2", "message", "skill_suggestion"),
            header(5, "ev4", "ev3", "message", "turn_changes"),
            header(6, "a1", "ev4", "message", "assistant"),
            header(7, "a2", "u1", "message", "assistant"),
        )
        val messages = listOf(UserMessage("u1", 1, "hi"), AssistantText("a2", 7, "second"))
        val switcher = MessageVariantProjection.switchers(headers, messages)["a2"]!!
        assertEquals(2, switcher.count)
        assertEquals("a1", switcher.prevRootId)
        assertEquals("a1", MessageVariantProjection.latestLeaf("a1", headers))
    }

    @Test
    fun `subagent under earlier turn does not leak into next user turn variants`() {
        val headers = listOf(
            header(1, "u1", null, "message", "user"),
            header(2, "a1", "u1", "message", "assistant"),
            header(3, "sub_u1", "a1", "message", "user"),
            header(4, "sub_a1", "sub_u1", "message", "assistant"),
            header(5, "u2", "a1", "message", "user"),
            header(6, "a2", "u2", "message", "assistant"),
        )
        val lanes = listOf(lane(SessionTreeStore.MAIN_LANE, "a2"), lane("subagent:1", "sub_a1"))
        val excluded = MessageVariantProjection.foreignLaneEntryIds(headers, lanes)
        assertEquals(setOf("sub_u1", "sub_a1"), excluded)
        val messages = listOf(
            UserMessage("u1", 1, "first"),
            AssistantText("a1", 2, "reply1"),
            UserMessage("u2", 5, "second"),
            AssistantText("a2", 6, "reply2"),
        )
        val switchers = MessageVariantProjection.switchers(headers, messages, excluded)
        assertEquals(0, switchers.size)
        assertEquals("a2", MessageVariantProjection.latestLeaf("a1", headers, excluded))
    }

    @Test
    fun `subagent under later turn of edited user branch preserves entire branch when anchored`() {
        val headers = listOf(
            header(1, "u0", null, "message", "user"),
            header(2, "a0", "u0", "message", "assistant"),
            header(3, "u1", "a0", "message", "user"),
            header(4, "a1", "u1", "message", "assistant"),
            header(5, "u2", "a1", "message", "user"),
            header(6, "a2", "u2", "message", "assistant"),
            header(7, "sub_u1", "a2", "message", "user"),
            header(8, "sub_a1", "sub_u1", "message", "assistant"),
            header(9, "u1_new", "a0", "message", "user"),
        )
        val lanes = listOf(lane(SessionTreeStore.MAIN_LANE, "u1_new"), lane("subagent:1", "sub_a1"))
        val excluded = MessageVariantProjection.foreignLaneEntryIds(headers, lanes, foreignRootIds = setOf("sub_u1"))
        assertEquals(setOf("sub_u1", "sub_a1"), excluded)
        assertEquals("a2", MessageVariantProjection.latestLeaf("u1", headers, excluded))

        val unanchoredExcluded = MessageVariantProjection.foreignLaneEntryIds(headers, lanes)
        assertEquals(setOf("sub_u1", "sub_a1"), unanchoredExcluded)
        assertEquals("a2", MessageVariantProjection.latestLeaf("u1", headers, unanchoredExcluded))
    }
}
