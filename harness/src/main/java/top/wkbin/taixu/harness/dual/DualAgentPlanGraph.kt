package top.wkbin.taixu.harness.dual

/**
 * 双智能体计划 DAG 状态合并、级联失败与悬空/循环依赖检测辅助。
 */
internal fun mergePlanPreservingCompleted(
    steps: MutableList<PlanStep>,
    incoming: List<PlanStep>,
) {
    val previousStatus = steps.associate { it.id to it.status }
    val previousSummary = steps.associate { it.id to it.resultSummary }
    steps.clear()
    steps.addAll(
        incoming.map { step ->
            if (previousStatus[step.id] == StepStatus.COMPLETED) {
                step.copy(status = StepStatus.COMPLETED, resultSummary = previousSummary[step.id])
            } else {
                step
            }
        },
    )
}

internal fun cascadeStepFailures(
    steps: MutableList<PlanStep>,
    onFailed: (PlanStep) -> Unit,
) {
    val failedIds = steps.filter { it.status == StepStatus.FAILED }.mapTo(hashSetOf()) { it.id }
    if (failedIds.isEmpty()) return
    var changed = true
    while (changed) {
        changed = false
        for (index in steps.indices) {
            val step = steps[index]
            if (step.status == StepStatus.PENDING && step.dependencies.any { it in failedIds }) {
                val cascaded = step.copy(status = StepStatus.FAILED, resultSummary = "前置工序失败，已级联标记为失败")
                steps[index] = cascaded
                failedIds.add(step.id)
                onFailed(cascaded)
                changed = true
            }
        }
    }
}

internal fun failDeadlockedSteps(
    steps: MutableList<PlanStep>,
    completedStepIds: Set<String>,
    onFailed: (PlanStep) -> Unit,
): List<Pair<PlanStep, StepExecutionResult>> {
    val allIds = steps.mapTo(hashSetOf()) { it.id }
    val deadlocked = mutableListOf<Pair<PlanStep, StepExecutionResult>>()
    for (index in steps.indices) {
        val step = steps[index]
        if (step.status != StepStatus.PENDING) continue
        val missing = step.dependencies.filter { it !in allIds }
        val reason = if (missing.isNotEmpty()) {
            "前置依赖不存在：${missing.joinToString()}"
        } else {
            val unresolved = step.dependencies.filter { it !in completedStepIds }
            "步骤依赖存在循环：${unresolved.joinToString()}"
        }
        val failedStep = step.copy(status = StepStatus.FAILED, resultSummary = reason)
        steps[index] = failedStep
        onFailed(failedStep)
        deadlocked += failedStep to StepExecutionResult(
            stepId = step.id,
            success = false,
            summary = reason,
            diffStat = null,
            toolCallsCount = 0,
            durationMs = 0L,
        )
    }
    return deadlocked
}
