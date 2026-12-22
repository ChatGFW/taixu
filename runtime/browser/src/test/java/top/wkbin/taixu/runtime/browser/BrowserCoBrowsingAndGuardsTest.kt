package top.wkbin.taixu.runtime.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.runtime.browser.engine.BrowserCoBrowsingTouchGuard
import top.wkbin.taixu.runtime.browser.engine.PageLoans
import top.wkbin.taixu.runtime.browser.inject.BlobDownloadCaptureInstaller
import top.wkbin.taixu.runtime.browser.js.ReadOnlyJsGuard

class BrowserCoBrowsingAndGuardsTest {

    private class FakeBorrower(
        private val acceptTake: Boolean = true,
        private val acceptAdopt: Boolean = true,
    ) : PageLoans.Borrower<String> {
        val events = mutableListOf<String>()

        override fun take(tab: String): Boolean {
            events += "take:$tab"
            return acceptTake
        }

        override fun giveBack(tab: String) {
            events += "giveBack:$tab"
        }

        override fun swap(prev: String, next: String) {
            events += "swap:$prev->$next"
        }

        override fun adopt(tab: String): Boolean {
            events += "adopt:$tab"
            return acceptAdopt
        }

        override fun touched() {
            events += "touched"
        }
    }

    @Test
    fun `pageLoans full lifecycle offer claim bind swap touch end`() {
        val loans = PageLoans<String>()
        loans.offer("conv-1")
        assertEquals("conv-1", loans.offeredTo)
        assertNull(loans.claim("conv-other", "run-1", "tab-1"))
        assertNull(loans.claim("conv-1", "run-1", null))

        val loan = loans.claim("conv-1", "run-1", "tab-1")
        assertNotNull(loan)
        assertNull(loans.offeredTo)
        assertEquals("conv-1", loans.lentTo.value)
        // 重复认领被拒
        loans.offer("conv-2")
        assertNull(loans.claim("conv-2", "run-2", "tab-2"))

        val borrower = FakeBorrower()
        assertTrue(loans.bind(loan!!, borrower))
        loans.swapped("tab-1", "tab-popup")
        assertEquals("tab-popup", loan.tab)
        loans.touched("tab-1") // 旧 tab 不再触发
        loans.touched("tab-popup")
        assertEquals(1, loan.touches)

        // 非持有 runKey 无法归还
        loans.end("run-wrong")
        assertNotNull(loans.current)

        loans.end("run-1")
        assertNull(loans.current)
        assertNull(loans.lentTo.value)
        assertEquals(listOf("take:tab-1", "swap:tab-1->tab-popup", "touched", "giveBack:tab-popup"), borrower.events)
    }

    @Test
    fun `pageLoans bind failure and closing adopt fallback`() {
        val loans = PageLoans<String>()
        loans.offer("c1")
        val rejected = loans.claim("c1", "r1", "t1")!!
        assertFalse(loans.bind(rejected, FakeBorrower(acceptTake = false)))
        assertNull(loans.current)
        assertNull(loans.lentTo.value)

        // closing 时 adopt=true：由任务收养，不再 giveBack
        loans.offer("c1")
        val adoptedLoan = loans.claim("c1", "r2", "t2")!!
        val adopter = FakeBorrower(acceptAdopt = true)
        assertTrue(loans.bind(adoptedLoan, adopter))
        assertTrue(loans.closing("t2"))
        assertNull(loans.current)
        assertEquals(listOf("take:t2", "adopt:t2"), adopter.events)

        // closing 时 adopt=false：回退 giveBack
        loans.offer("c2")
        val nonAdoptedLoan = loans.claim("c2", "r3", "t3")!!
        val decliner = FakeBorrower(acceptAdopt = false)
        assertTrue(loans.bind(nonAdoptedLoan, decliner))
        assertFalse(loans.closing("t3"))
        assertNull(loans.current)
        assertEquals(listOf("take:t3", "adopt:t3", "giveBack:t3"), decliner.events)
    }

    @Test
    fun `touch guard pauses only on loaned tab and clears on resume or end`() {
        val transitions = mutableListOf<Boolean>()
        val guard = BrowserCoBrowsingTouchGuard { paused -> transitions += paused }
        val borrower = FakeBorrower()

        // 未借出时触碰不暂停
        guard.onUserTouchDown("t1")
        assertFalse(guard.isPausedForTouch())

        guard.pageLoans.offer("conv-a")
        val loan = guard.pageLoans.claim("conv-a", "run-a", "t1")!!
        assertTrue(guard.pageLoans.bind(loan, borrower))
        assertEquals("conv-a", guard.activeLoanSession.value)

        // 触碰其他 tab 不暂停
        guard.onUserTouchDown("t-other")
        assertFalse(guard.isPausedForTouch())

        // 触碰当前借出 tab 立即暂停并回调一次
        guard.onUserTouchDown("t1")
        guard.onUserTouchDown("t1")
        assertTrue(guard.isPausedForTouch())
        assertEquals(listOf(true), transitions)
        assertEquals(2, loan.touches)

        guard.resumeAfterTouch()
        assertFalse(guard.isPausedForTouch())
        assertEquals(listOf(true, false), transitions)

        guard.onUserTouchDown("t1")
        guard.endLoan("run-a")
        assertFalse(guard.isPausedForTouch())
        assertNull(guard.activeLoanSession.value)
        assertEquals(listOf(true, false, true, false), transitions)

        // Direct pageLoans.end() or closing(unrelatedTab) behavior.
        guard.pageLoans.offer("conv-b")
        val loanB = guard.pageLoans.claim("conv-b", "run-b", "tb")!!
        assertTrue(guard.pageLoans.bind(loanB, borrower))
        guard.onUserTouchDown("tb")
        assertTrue(guard.isPausedForTouch())
        guard.pageLoans.offer("conv-next")
        assertFalse(guard.pageLoans.closing("unrelated-tab"))
        assertEquals("conv-next", guard.pageLoans.offeredTo)
        guard.pageLoans.end("run-b")
        assertFalse(guard.isPausedForTouch())
    }

    @Test
    fun `readOnlyJsGuard validates selectors and wraps scripts with side-channel protections`() {
        ReadOnlyJsGuard.validateSelectorOrThrow("input[name='email']")
        var threw = false
        try {
            ReadOnlyJsGuard.validateSelectorOrThrow("input[v\\61 lue^='p']")
        } catch (_: SecurityException) {
            threw = true
        }
        assertTrue(threw)

        // Unbalanced breakout payload must be rejected before wrapping.
        var breakoutBlocked = false
        try { ReadOnlyJsGuard.wrapReadOnlyScript("}); alert(1); (function(){") } catch (_: SecurityException) { breakoutBlocked = true }
        assertTrue(breakoutBlocked)

        val wrapped = ReadOnlyJsGuard.wrapReadOnlyScript("return document.querySelector('h1');")
        assertTrue(wrapped.contains("selectsByValue"))
        assertTrue(wrapped.contains("__taixuSafeValue"))
        assertTrue(wrapped.contains("tok.startsWith('cc-')"))
        assertTrue(wrapped.contains("type === 'password'"))
        assertTrue(wrapped.contains("'fetch'"))
        assertTrue(wrapped.contains("'XMLHttpRequest'"))
        assertTrue(wrapped.contains("'WebSocket'"))
        assertTrue(wrapped.contains("'EventSource'"))
        assertTrue(wrapped.contains("'sendBeacon'"))
        assertTrue(wrapped.contains("Document.prototype"))
        assertTrue(wrapped.contains("Element.prototype"))
        assertTrue(wrapped.contains("HTMLIFrameElement"))
        assertTrue(wrapped.contains("_call.call(_test"))
        assertTrue(wrapped.contains("createElement"))
        assertFalse(wrapped.contains("new Function("))
        assertTrue(wrapped.contains("finally"))
        assertTrue(wrapped.contains("_restore();"))
        assertTrue(wrapped.contains("})(function(){"))
    }

    @Test
    fun `readOnlyJsGuard skips regex literals fail-closed against division smuggling`() {
        // Unbalanced delimiters inside unambiguous regex literals (and template interpolation) are accepted.
        val validRegex = "const m = s.match(/\\(/g); const r = /[/(]/i; return /\\)/;"
        ReadOnlyJsGuard.wrapReadOnlyScript(validRegex)
        ReadOnlyJsGuard.wrapReadOnlyScript("return `\${/\\(/.test(s)}`;")

        // Ambiguous division positions and invalid regex literals must remain rejected.
        val rejected = listOf(
            "obj.return / 1; })(); evil(); // /",
            "x++ / 1; })(); evil(); // /",
            "const of = 10; of / 1; })(); evil(); // /",
            "(1) / 2; })(); evil(); // /",
            "const r = /\\(",
            "const r = /\\(\n/",
        )
        for (payload in rejected) {
            var threw = false
            try {
                ReadOnlyJsGuard.wrapReadOnlyScript(payload)
            } catch (_: SecurityException) {
                threw = true
            }
            assertTrue("Expected SecurityException for: $payload", threw)
        }
    }

    @Test
    fun `blobDownloadCaptureInstaller builds safe scripts and parses payloads`() {
        val script = BlobDownloadCaptureInstaller.captureBootstrapScript(maxEntries = 16, revokeDelayMs = 15_000L)
        assertTrue(script.contains("window.__taixuBlobCaptureInstalled"))
        assertTrue(script.contains("MAX_ENTRIES = 16"))
        assertTrue(script.contains("REVOKE_DELAY_MS = 15000"))
        assertTrue(script.contains("MAX_TOTAL_BYTES"))
        assertTrue(script.contains("origRevoke(url)"))
        assertTrue(script.contains("URL.createObjectURL"))
        assertTrue(script.contains("URL.revokeObjectURL"))
        assertTrue(script.contains("window.__taixuStartReadBlob"))
        assertTrue(script.contains("window.__taixuPollReadBlob"))
        assertFalse(script.contains("return new Promise"))

        val expr = BlobDownloadCaptureInstaller.startReadBlobExpression("r1", "blob:https://example.test/\"abc\"", 4096L)
        assertTrue(expr.contains("4096"))
        assertTrue(expr.contains("\\\"abc\\\""))
        val pollExpr = BlobDownloadCaptureInstaller.pollReadBlobExpression("r1")
        assertTrue(pollExpr.contains("__taixuPollReadBlob"))

        val ok = BlobDownloadCaptureInstaller.parseBlobPayload(
            """ "{\"ok\":true,\"status\":\"done\",\"mimeType\":\"application/pdf\",\"size\":4,\"base64\":\"YWJjZA==\"}" """.trim(),
        )
        assertTrue(ok.ok)
        assertEquals("done", ok.status)
        assertEquals("application/pdf", ok.mimeType)
        assertEquals(4L, ok.size)
        assertEquals("YWJjZA==", ok.base64)

        val pending = BlobDownloadCaptureInstaller.parseBlobPayload("""{"ok":false,"status":"pending"}""")
        assertFalse(pending.ok)
        assertEquals("pending", pending.status)

        val tooLarge = BlobDownloadCaptureInstaller.parseBlobPayload(
            """{"ok":false,"error":"blob_too_large","size":99999999,"mimeType":"video/mp4"}""",
        )
        assertFalse(tooLarge.ok)
        assertEquals("blob_too_large", tooLarge.error)
        assertEquals(99999999L, tooLarge.size)

        val empty = BlobDownloadCaptureInstaller.parseBlobPayload("null")
        assertFalse(empty.ok)
        assertEquals("empty_payload", empty.error)
    }
}
