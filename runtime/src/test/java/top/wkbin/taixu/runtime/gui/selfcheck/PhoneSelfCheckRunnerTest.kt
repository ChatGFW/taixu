package top.wkbin.taixu.runtime.gui.selfcheck

import android.content.Intent
import android.graphics.Rect
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import top.wkbin.taixu.runtime.R
import top.wkbin.taixu.runtime.gui.GuiNode
import top.wkbin.taixu.runtime.gui.ScreenObservation
import top.wkbin.taixu.runtime.gui.ocr.GuiLocalOcrResult

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneSelfCheckRunnerTest {
    private val pkg = RuntimeEnvironment.getApplication().packageName
    private val validPngHeader = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    ) + ByteArray(64) { 1 }

    @Test
    fun `full selfcheck drives real target activity through tap and chinese input and always cleans up`(): Unit = runBlocking {
        var controller: ActivityController<PhoneSelfCheckTargetActivity>? = null
        var activeRunId = ""
        var cleanedUp = false

        val fakeDriver = object : PhoneSelfCheckDriver {
            override val mode: PhoneSelfCheckMode = PhoneSelfCheckMode.MAIN_SCREEN
            override suspend fun checkPrerequisites() = StageStatus.PASS to "fake ok"

            override suspend fun launchTarget(runId: String, fullMode: Boolean): Result<String> {
                activeRunId = runId
                val intent = Intent(RuntimeEnvironment.getApplication(), PhoneSelfCheckTargetActivity::class.java).apply {
                    putExtra(PhoneSelfCheckContract.EXTRA_RUN_ID, runId)
                    putExtra(PhoneSelfCheckContract.EXTRA_FULL_MODE, fullMode)
                }
                controller = Robolectric.buildActivity(PhoneSelfCheckTargetActivity::class.java, intent).create().start().resume()
                return Result.success("launched")
            }

            override suspend fun captureScreenshotPng(): Result<ByteArray> = Result.success(validPngHeader)

            override suspend fun observeTree(): Result<ScreenObservation> {
                val act = controller!!.get()
                val counterText = act.findViewById<TextView>(R.id.taixu_selfcheck_counter).text.toString()
                val editText = act.findViewById<EditText?>(R.id.taixu_selfcheck_edit)?.text?.toString().orEmpty()
                return Result.success(
                    ScreenObservation(
                        packageName = pkg,
                        activityName = PhoneSelfCheckContract.TARGET_ACTIVITY_CLASS,
                        nodes = listOf(
                            GuiNode(0, "", PhoneSelfCheckContract.markerToken(activeRunId), PhoneSelfCheckContract.viewId(pkg, PhoneSelfCheckContract.MARKER_ID_NAME), "android.view.View", pkg, false, false, false, Rect(10, 10, 80, 40)),
                            GuiNode(1, counterText, "", PhoneSelfCheckContract.viewId(pkg, PhoneSelfCheckContract.COUNTER_ID_NAME), "android.widget.TextView", pkg, false, false, false, Rect(10, 50, 80, 90)),
                            GuiNode(2, "点击自检按钮", "", PhoneSelfCheckContract.viewId(pkg, PhoneSelfCheckContract.BUTTON_ID_NAME), "android.widget.Button", pkg, true, false, false, Rect(10, 100, 300, 180)),
                            GuiNode(3, editText, "自检输入框", PhoneSelfCheckContract.viewId(pkg, PhoneSelfCheckContract.EDIT_ID_NAME), "android.widget.EditText", pkg, true, false, true, Rect(10, 200, 300, 280)),
                        ),
                    ),
                )
            }

            override suspend fun tap(x: Int, y: Int): Result<String> {
                if (x in 10..300 && y in 100..180) {
                    controller!!.get().findViewById<Button>(R.id.taixu_selfcheck_button).performClick()
                } else if (x in 10..300 && y in 200..280) {
                    controller!!.get().findViewById<EditText>(R.id.taixu_selfcheck_edit).requestFocus()
                }
                return Result.success("tapped")
            }

            override suspend fun setText(text: String): Result<String> {
                controller!!.get().findViewById<EditText>(R.id.taixu_selfcheck_edit).setText(text)
                return Result.success("typed")
            }

            override suspend fun runLocalOcr(pngBytes: ByteArray): GuiLocalOcrResult =
                GuiLocalOcrResult.Recognized(listOf(GuiLocalOcrResult.Line("点击自检按钮", 10, 100, 200, 140)))

            override suspend fun cleanup() {
                cleanedUp = true
            }
        }

        val runner = PhoneSelfCheckRunner({ fakeDriver }, { fakeDriver }, clockMs = { 1000L }, sleepMs = {})
        val report = runner.run(PhoneSelfCheckMode.MAIN_SCREEN, PhoneSelfCheckProfile.FULL)

        assertTrue(report.overallPassed)
        assertTrue(cleanedUp)
        assertEquals(StageStatus.PASS, report.items.first { it.stage == PhoneSelfCheckStage.TAP_INJECTION }.status)
        assertEquals(StageStatus.PASS, report.items.first { it.stage == PhoneSelfCheckStage.TEXT_INPUT_ASCII }.status)
        assertEquals(StageStatus.PASS, report.items.first { it.stage == PhoneSelfCheckStage.TEXT_INPUT_ZH }.status)
        assertEquals(StageStatus.PASS, report.items.first { it.stage == PhoneSelfCheckStage.LOCAL_OCR_PROBE }.status)
        assertEquals(StageStatus.PASS, report.items.last().status)
        assertTrue(controller!!.get().isFinishing)
        assertTrue(report.formatDiagnosticText().contains("核心控制链路全线畅通"))
    }

    @Test
    fun `unmatched intent immediately finishes TargetActivity and failed launch still runs cleanup`(): Unit = runBlocking {
        val rogueIntent = Intent(RuntimeEnvironment.getApplication(), PhoneSelfCheckTargetActivity::class.java).apply {
            putExtra(PhoneSelfCheckContract.EXTRA_RUN_ID, "00000000-0000-4000-8000-000000000099")
        }
        val rogueAct = Robolectric.buildActivity(PhoneSelfCheckTargetActivity::class.java, rogueIntent).create().get()
        assertTrue(rogueAct.isFinishing)

        var cleanedUp = false
        val failingDriver = object : PhoneSelfCheckDriver {
            override val mode: PhoneSelfCheckMode = PhoneSelfCheckMode.VIRTUAL_DISPLAY
            override suspend fun checkPrerequisites() = StageStatus.PASS to "ok"
            override suspend fun launchTarget(runId: String, fullMode: Boolean) = Result.failure<String>(IllegalStateException("no virtual display"))
            override suspend fun captureScreenshotPng() = error("unused")
            override suspend fun observeTree() = error("unused")
            override suspend fun tap(x: Int, y: Int) = error("unused")
            override suspend fun setText(text: String) = error("unused")
            override suspend fun runLocalOcr(pngBytes: ByteArray) = GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.NOT_INSTALLED)
            override suspend fun cleanup() { cleanedUp = true }
        }
        val runner = PhoneSelfCheckRunner({ failingDriver }, { failingDriver }, clockMs = { 500L }, sleepMs = {})
        val report = runner.run(PhoneSelfCheckMode.VIRTUAL_DISPLAY)
        assertFalse(report.overallPassed)
        assertTrue(cleanedUp)
    }

    @Test
    fun `rejects concurrent selfcheck execution with mutual exclusion`(): Unit = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val blockingDriver = object : PhoneSelfCheckDriver {
            override val mode: PhoneSelfCheckMode = PhoneSelfCheckMode.MAIN_SCREEN
            override suspend fun checkPrerequisites(): Pair<StageStatus, String> {
                gate.await()
                return StageStatus.FAIL to "stopped"
            }
            override suspend fun launchTarget(runId: String, fullMode: Boolean) = Result.failure<String>(IllegalStateException("stop"))
            override suspend fun captureScreenshotPng() = error("unused")
            override suspend fun observeTree() = error("unused")
            override suspend fun tap(x: Int, y: Int) = error("unused")
            override suspend fun setText(text: String) = error("unused")
            override suspend fun runLocalOcr(pngBytes: ByteArray) = GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.DISABLED)
            override suspend fun cleanup() = Unit
        }
        val runner = PhoneSelfCheckRunner({ blockingDriver }, { blockingDriver }, clockMs = { 10L }, sleepMs = {})
        val first = async { runner.run(PhoneSelfCheckMode.MAIN_SCREEN) }
        kotlinx.coroutines.yield()
        val second = runner.run(PhoneSelfCheckMode.MAIN_SCREEN)
        assertFalse(second.overallPassed)
        assertTrue(second.summary.contains("互斥"))
        gate.complete(Unit)
        first.await()
        Unit
    }
}
