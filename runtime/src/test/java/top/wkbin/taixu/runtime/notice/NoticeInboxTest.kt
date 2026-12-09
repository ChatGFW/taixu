package top.wkbin.taixu.runtime.notice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeInboxTest {

    @Test
    fun `access and listener binding follow enabled granted unlocked gates`() {
        assertFalse(NoticeAccess(enabled = true, granted = true, unlocked = false).open)
        assertFalse(NoticeAccess(enabled = false, granted = true, unlocked = true).open)
        assertTrue(NoticeAccess(enabled = true, granted = true, unlocked = true).open)

        assertEquals(NoticeBinding.UNBIND, noticeBinding(NoticeAccess(enabled = false, granted = true, unlocked = true), connected = true))
        assertEquals(NoticeBinding.REBIND, noticeBinding(NoticeAccess(enabled = true, granted = true, unlocked = true), connected = false))
        assertEquals(NoticeBinding.KEEP, noticeBinding(NoticeAccess(enabled = true, granted = true, unlocked = true), connected = true))
    }

    @Test
    fun `filter blocks otp split secrets invisible obfuscation ongoing notices and masks PII`() {
        assertFalse(NoticeFilter.acceptsCategory("alarm", ongoing = false, foreground = false))
        assertFalse(NoticeFilter.acceptsCategory("msg", ongoing = true, foreground = false))
        assertTrue(NoticeFilter.acceptsCategory("msg", ongoing = false, foreground = false))

        // Chinese OTP across split fields + zero-width obfuscation
        assertNull(NoticeFilter.segment(listOf("你的验\u200B证码", "482910，5分钟内有效")))
        assertNull(NoticeFilter.segment(listOf("Sign-in notification", "Your verification code is 739104")))
        assertNull(NoticeFilter.segment(listOf("安全中心", "动态码：A9B2C3")))

        // Regular message keeps content, masks valid resident ID, and truncates safely by code points
        val normal = NoticeFilter.segment(listOf("顺丰速运", "您的快递已到驿站，核对身份证 110105199001010010"))
        assertNotNull(normal)
        assertTrue(normal!!.contains("顺丰速运 · 您的快递已到驿站"))
        assertTrue(normal.contains("****0010"))
        assertFalse(normal.contains("110105199001010010"))

        val emojiLong = "🚀".repeat(520)
        val truncated = NoticeFilter.segment(listOf(emojiLong))
        assertNotNull(truncated)
        assertEquals(500, truncated!!.codePointCount(0, truncated.length))
    }

    @Test
    fun `inbox anonymizes keys evicts LRU and expired entries and supports snapshot filter`() {
        val ids = NoticeIds(ByteArray(32) { 7 })
        val k1 = ids.digest("notice", "com.a:1")
        val k2 = ids.digest("notice", "com.b:2")
        assertNotEquals(k1, k2)
        assertEquals(k1, ids.digest("notice", "com.a:1"))

        val inbox = NoticeInbox(maxEntries = 2, maxSegmentsPerEntry = 2, ttlMs = 1_000L)
        inbox.add("com.a", "AppA", k1, postedAtMs = 100L, text = "msg1", nowMs = 100L)
        inbox.add("com.a", "AppA", k1, postedAtMs = 150L, text = "msg2", nowMs = 150L)
        inbox.add("com.a", "AppA", k1, postedAtMs = 200L, text = "msg3", nowMs = 200L)
        assertEquals(1, inbox.size(nowMs = 200L))
        assertEquals(listOf("msg2", "msg3"), inbox.snapshot(nowMs = 200L).single().segments.map { it.text })

        inbox.add("com.b", "AppB", k2, postedAtMs = 300L, text = "hello", nowMs = 300L)
        assertEquals(1, inbox.snapshot(packageFilter = "com.b", nowMs = 300L).size)

        // Adding third entry evicts oldest (k1)
        val k3 = ids.digest("notice", "com.c:3")
        inbox.add("com.c", "AppC", k3, postedAtMs = 400L, text = "world", nowMs = 400L)
        assertEquals(2, inbox.size(nowMs = 400L))
        assertTrue(inbox.snapshot(packageFilter = "com.a", nowMs = 400L).isEmpty())

        // Advancing beyond TTL expires k2 and k3
        assertEquals(0, inbox.size(nowMs = 2_000L))
    }
}
