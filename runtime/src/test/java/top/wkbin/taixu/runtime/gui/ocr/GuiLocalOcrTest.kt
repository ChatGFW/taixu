package top.wkbin.taixu.runtime.gui.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.ScreenObservation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GuiLocalOcrTest {
    @After
    fun tearDown() {
        GuiLocalOcrRegistry.register(null)
    }

    @Test
    fun `boundary enforces preconditions deadline cancellation bounds and leak-free diagnostics`() {
        val secretBody = "极密验证码123456"
        var now = 100L
        var called = false

        val notRequested = GuiLocalOcrBoundary.read(
            requested = false, privacyAllowed = true, width = 100, height = 100,
            deadlineUptimeMs = 500L, clock = { now }, cancelled = { false },
        ) { called = true; GuiLocalOcrResult.Recognized(emptyList()) }
        assertEquals(GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.NOT_REQUESTED), notRequested)
        assertFalse(called)

        val noPrivacy = GuiLocalOcrBoundary.read(
            requested = true, privacyAllowed = false, width = 100, height = 100,
            deadlineUptimeMs = 500L, clock = { now }, cancelled = { false },
        ) { GuiLocalOcrResult.Recognized(emptyList()) }
        assertEquals(GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.PRIVACY_UNVERIFIED), noPrivacy)

        val expired = GuiLocalOcrBoundary.read(
            requested = true, privacyAllowed = true, width = 100, height = 100,
            deadlineUptimeMs = 100L, clock = { now }, cancelled = { false },
        ) { GuiLocalOcrResult.Recognized(emptyList()) }
        assertEquals(GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.DEADLINE), expired)

        val lateFinish = GuiLocalOcrBoundary.read(
            requested = true, privacyAllowed = true, width = 100, height = 100,
            deadlineUptimeMs = 200L, clock = { now }, cancelled = { false },
        ) {
            now = 250L
            GuiLocalOcrResult.Recognized(listOf(GuiLocalOcrResult.Line(secretBody, 1, 1, 10, 10)))
        }
        assertEquals(GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.DEADLINE), lateFinish)
        now = 100L

        val outOfBounds = GuiLocalOcrBoundary.read(
            requested = true, privacyAllowed = true, width = 100, height = 100,
            deadlineUptimeMs = 500L, clock = { now }, cancelled = { false },
        ) {
            GuiLocalOcrResult.Recognized(listOf(GuiLocalOcrResult.Line("bad", 10, 10, 120, 50)))
        }
        assertEquals(GuiLocalOcrResult.Failed(GuiLocalOcrResult.Failure.INVALID_RESULT), outOfBounds)

        val badConf = GuiLocalOcrBoundary.read(
            requested = true, privacyAllowed = true, width = 100, height = 100,
            deadlineUptimeMs = 500L, clock = { now }, cancelled = { false },
        ) {
            GuiLocalOcrResult.Recognized(listOf(GuiLocalOcrResult.Line("bad", 1, 1, 10, 10, confidence = Float.NaN)))
        }
        assertEquals(GuiLocalOcrResult.Failed(GuiLocalOcrResult.Failure.INVALID_RESULT), badConf)

        val tooMany = GuiLocalOcrBoundary.read(
            requested = true, privacyAllowed = true, width = 1000, height = 1000,
            deadlineUptimeMs = 500L, clock = { now }, cancelled = { false },
        ) {
            GuiLocalOcrResult.Recognized(List(257) { GuiLocalOcrResult.Line("L$it", 0, it, 50, it + 1) })
        }
        assertEquals(GuiLocalOcrResult.Failed(GuiLocalOcrResult.Failure.RESULT_LIMIT), tooMany)

        val tooBig = GuiLocalOcrBoundary.read(
            requested = true, privacyAllowed = true, width = 100, height = 100,
            deadlineUptimeMs = 500L, clock = { now }, cancelled = { false },
        ) {
            GuiLocalOcrResult.Recognized(listOf(GuiLocalOcrResult.Line("你".repeat(6_000), 1, 1, 10, 10)))
        }
        assertEquals(GuiLocalOcrResult.Failed(GuiLocalOcrResult.Failure.RESULT_LIMIT), tooBig)

        val valid = GuiLocalOcrBoundary.read(
            requested = true, privacyAllowed = true, width = 100, height = 100,
            deadlineUptimeMs = 500L, clock = { now }, cancelled = { false },
        ) {
            GuiLocalOcrResult.Recognized(listOf(GuiLocalOcrResult.Line(secretBody, 1, 1, 40, 20, confidence = 0.92f)))
        }
        assertTrue(valid is GuiLocalOcrResult.Recognized)
        val diag = GuiLocalOcrBoundary.diagnosticMessage(valid)
        assertEquals("recognized(1)", diag)
        assertFalse(diag.contains(secretBody))
    }

    @Test
    fun `fusion triggers on sparse tree scales coordinates deduplicates and masks PII`() {
        val sparseBase = ScreenObservation(
            packageName = "com.example.canvas",
            activityName = "GameActivity",
            nodes = listOf(
                GuiNode(
                    id = 0,
                    text = "立即充值",
                    contentDesc = "",
                    resourceId = "btn_pay",
                    className = "android.view.View",
                    packageName = "com.example.canvas",
                    clickable = true,
                    scrollable = false,
                    editable = false,
                    bounds = Rect(100, 100, 300, 200),
                ),
            ),
        )
        assertTrue(GuiLocalOcrFusion.shouldRunFallback(sparseBase))

        // Frame size 540x960 -> Display size 1080x1920 (2x scale)
        val ocr = GuiLocalOcrResult.Recognized(
            listOf(
                // Duplicate overlapping existing button in frame coords (50, 50, 150, 100) -> (100, 100, 300, 200)
                GuiLocalOcrResult.Line("立即充值", 50, 50, 150, 100),
                // Self-drawn text not in accessibility tree
                GuiLocalOcrResult.Line("开始游戏", 100, 300, 260, 360),
                // Valid resident ID must be masked before merging
                GuiLocalOcrResult.Line("110105199001010010", 100, 400, 400, 440),
            ),
        )
        val outcome = GuiLocalOcrFusion.merge(
            base = sparseBase,
            ocrResult = ocr,
            frameWidth = 540,
            frameHeight = 960,
            displayWidth = 1080,
            displayHeight = 1920,
        )
        assertEquals(2, outcome.addedOcrNodes)
        assertEquals(1, outcome.filteredDuplicateLines)
        val obs = outcome.observation
        assertNotNull(obs)
        assertEquals(3, obs!!.nodes.size)
        // Original accessibility node keeps its ID and text
        assertEquals(0, obs.nodes[0].id)
        assertEquals("立即充值", obs.nodes[0].text)
        // Scaled bounds: (100,300,260,360) * 2 -> (200,600,520,720)
        assertEquals(1, obs.nodes[1].id)
        assertEquals("开始游戏", obs.nodes[1].text)
        assertEquals(GuiLocalOcrFusion.OCR_NODE_CLASS, obs.nodes[1].className)
        assertEquals(Rect(200, 600, 520, 720), obs.nodes[1].bounds)
        // Resident ID is masked
        assertTrue(obs.nodes[2].text.contains("****0010"))
        assertFalse(obs.nodes[2].text.contains("110105199001010010"))
    }

    @Test
    fun `registry switches cleanly between custom backend and NoLocalOcr`() {
        val fake = object : GuiLocalOcr {
            override val id: String = "fake"
            override val displayName: String = "测试 OCR"
            override val unavailableReason: GuiLocalOcrResult.Reason? = null
            override fun recognize(bitmap: Bitmap, deadlineUptimeMs: Long, cancelled: () -> Boolean) =
                GuiLocalOcrResult.Recognized(emptyList())
        }
        GuiLocalOcrRegistry.register(fake)
        assertEquals("fake", GuiLocalOcrRegistry.activeBackend().id)
        assertTrue(GuiLocalOcrRegistry.statusSummary().contains("测试 OCR"))

        GuiLocalOcrRegistry.register(null)
        assertEquals("none", GuiLocalOcrRegistry.activeBackend().id)
    }
}
