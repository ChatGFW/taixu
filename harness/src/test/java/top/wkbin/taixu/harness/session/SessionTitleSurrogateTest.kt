package top.wkbin.taixu.harness.session

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.database.HarnessSessionEntity
import top.wkbin.taixu.core.database.HarnessSessionRepository
import top.wkbin.taixu.core.model.ChunkedText
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.UserMessage

class SessionTitleSurrogateTest {

    private class FakeSessions : HarnessSessionRepository {
        var title = "新会话"
        var renamedTitle: String? = null
        override suspend fun findById(id: String) = HarnessSessionEntity(
            id = id,
            title = title,
            createdAt = 1L,
            updatedAt = 1L,
            modelId = "profile-1",
        )
        override suspend fun rename(id: String, newTitle: String, updatedAt: Long) {
            renamedTitle = newTitle
            title = newTitle
        }
        override fun observeAll() = throw UnsupportedOperationException()
        override suspend fun upsert(session: HarnessSessionEntity) = throw UnsupportedOperationException()
        override suspend fun touch(id: String, updatedAt: Long) = throw UnsupportedOperationException()
        override suspend fun setPinned(id: String, pinnedAt: Long) = Unit
        override suspend fun setApprovalMode(id: String, approvalMode: String, updatedAt: Long) = throw UnsupportedOperationException()
        override suspend fun setApprovalModeForAll(approvalMode: String, updatedAt: Long) = throw UnsupportedOperationException()
        override suspend fun setRunMode(id: String, runMode: String, updatedAt: Long) = throw UnsupportedOperationException()
        override suspend fun setModelSelection(id: String, modelId: String?, modelVariant: String?, updatedAt: Long) = throw UnsupportedOperationException()
        override suspend fun deleteSession(id: String) = throw UnsupportedOperationException()
        override suspend fun countInRange(start: Long?, end: Long?): Int = throw UnsupportedOperationException()
        override suspend fun listAll(): List<HarnessSessionEntity> = throw UnsupportedOperationException()
    }

    @Test
    fun `maybeGenerate truncates generated title at surrogate boundary without lone high surrogate`() = runTest {
        val sessions = FakeSessions()
        val rocket = "\uD83D\uDE80"
        // Prefix length 3 + 12 rockets = 27 UTF-16 chars; char 24 splits the 11th rocket.
        val rawTitle = "abc" + rocket.repeat(12)
        val gen = SessionTitleGenerator(
            sessions = sessions,
            modelPort = SessionTitleModelPort { _, _, _, _ -> "「$rawTitle」。" },
            log = object : SessionTitleLog {
                override fun info(message: String) = Unit
                override fun error(message: String, failure: Throwable) = Unit
            },
        )

        gen.maybeGenerate(
            sessionId = "s1",
            conversation = listOf(
                UserMessage(id = "u1", createdAt = 1L, text = "x"),
                AssistantText(id = "a1", createdAt = 2L, textContent = ChunkedText.of("y")),
            ),
        )

        val saved = sessions.renamedTitle!!
        assertTrue(saved.length <= SessionTitleGenerator.MAX_TITLE_CHARS)
        assertEquals("abc" + rocket.repeat(10), saved)
        assertFalse(saved.last().isHighSurrogate())
    }
}
