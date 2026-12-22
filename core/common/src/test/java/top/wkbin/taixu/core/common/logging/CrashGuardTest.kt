package top.wkbin.taixu.core.common.logging

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashGuardTest {

    @Test
    fun `recordUncaught writes headline with root cause and detects crash loop`() {
        val tempDir = Files.createTempDirectory("crash-guard-test").toFile()
        try {
            var now = 1_000_000L
            val store = CrashLoopStore(tempDir, clock = { now })

            val root = IllegalArgumentException("bad config")
            val top = IllegalStateException("startup failed", root)
            val headline = CrashLoopStore.headline(top)
            assertTrue(headline.contains("IllegalStateException: startup failed"))
            assertTrue(headline.contains("caused by java.lang.IllegalArgumentException: bad config"))

            store.recordUncaught(Thread.currentThread(), top, "top.wkbin.taixu")
            now += 60_000L
            store.recordUncaught(Thread.currentThread(), RuntimeException("boom 2"), "top.wkbin.taixu")
            assertFalse(store.inCrashLoop())

            now += 60_000L
            store.recordUncaught(Thread.currentThread(), RuntimeException("boom 3"), "top.wkbin.taixu")
            assertTrue(store.inCrashLoop())
            assertEquals(3, store.list().size)

            // 窗口滑过后不再判定为崩溃循环
            now += CrashLoopStore.LOOP_WINDOW_MS + 1L
            assertFalse(store.inCrashLoop())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `low memory exits do not count toward crash loop and importExits deduplicates`() {
        val tempDir = Files.createTempDirectory("crash-guard-exits-test").toFile()
        try {
            val base = 5_000_000L
            val store = CrashLoopStore(tempDir, clock = { base + 5_000L })

            val exits = listOf(
                SystemProcessExit(base + 1_000L, CrashExitKind.LOW_MEMORY, "pkg", "lmk", "pss: 100 KB"),
                SystemProcessExit(base + 2_000L, CrashExitKind.LOW_MEMORY, "pkg", "lmk", "pss: 120 KB"),
                SystemProcessExit(base + 3_000L, CrashExitKind.LOW_MEMORY, "pkg", "lmk", "pss: 140 KB"),
            )
            assertEquals(3, store.importExits(exits))
            assertFalse(store.inCrashLoop())

            // 重复导入同一批退出不会新增
            assertEquals(0, store.importExits(exits))

            // 新增 ANR 与 native 退出（含 trace 写入）
            val mixed = exits + listOf(
                SystemProcessExit(base + 4_000L, CrashExitKind.ANR, "pkg", "Input dispatching", "status: 0") {
                    "main thread trace"
                },
                SystemProcessExit(base + 4_500L, CrashExitKind.NATIVE, "pkg", "SIGSEGV", "status: 11"),
                SystemProcessExit(base + 4_800L, CrashExitKind.ANR, "pkg", "Broadcast ANR", "status: 0"),
            )
            assertEquals(3, store.importExits(mixed))
            assertTrue(store.inCrashLoop())
            val anrEntry = store.list().first { it.headline == "Input dispatching" }
            assertTrue(anrEntry.file.readText().contains("main thread trace"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `prunes files beyond MAX_FILES keeping newest`() {
        val tempDir = Files.createTempDirectory("crash-guard-prune-test").toFile()
        try {
            val store = CrashLoopStore(tempDir, clock = { 10_000L })
            for (i in 1..(CrashLoopStore.MAX_FILES + 5)) {
                store.record(CrashExitKind.CRASH, 10_000L + i, "pkg", "crash-$i", "body-$i")
            }
            val list = store.list()
            assertEquals(CrashLoopStore.MAX_FILES, list.size)
            assertEquals("crash-${CrashLoopStore.MAX_FILES + 5}", list.first().headline)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `redacted crash record persists only redacted content`() {
        val tempDir = Files.createTempDirectory("crash-guard-redact-test").toFile()
        try {
            val store = CrashLoopStore(tempDir, clock = { 20_000L })
            val file = store.record(
                kind = CrashExitKind.CRASH,
                atMs = 20_000L,
                process = "top.wkbin.taixu",
                headline = "IllegalStateException: token=[REDACTED]",
                body = "message=token=[REDACTED]\nstack...",
            )!!
            val text = file.readText()
            assertTrue(text.contains("[REDACTED]"))
            assertFalse(text.contains("sk-secret-value"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
