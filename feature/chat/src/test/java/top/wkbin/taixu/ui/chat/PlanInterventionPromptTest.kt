package top.wkbin.taixu.ui.chat

import org.junit.Assert.assertTrue
import org.junit.Test

class PlanInterventionPromptTest {

    @Test
    fun `formats pause priority and note interventions for selected step`() {
        val step = PlanStepUi(index = 2, title = "修改配置文件", isCompleted = false)

        val pause = PlanInterventionFormatter.pauseAtStep(step)
        assertTrue(pause.contains("#2"))
        assertTrue(pause.contains("暂停"))

        val prioritize = PlanInterventionFormatter.prioritizeStep(step)
        assertTrue(prioritize.contains("优先"))
        assertTrue(prioritize.contains("修改配置文件"))

        val blankNote = PlanInterventionFormatter.noteForStep(step, "   ")
        assertTrue(blankNote.contains("#2"))

        val customNote = PlanInterventionFormatter.noteForStep(step, "保留原有注释")
        assertTrue(customNote.contains("保留原有注释"))
        assertTrue(customNote.contains("#2"))
    }
}
