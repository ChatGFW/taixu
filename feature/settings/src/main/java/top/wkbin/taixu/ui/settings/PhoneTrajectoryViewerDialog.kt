package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.components.StatusBadge
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.settings.LocalizedText as Text

internal data class PhoneTrajectoryStepItem(
    val step: Int,
    val thought: String,
    val actions: List<String>,
    val outcomes: List<String>,
    val stateMs: Long,
    val llmMs: Long,
    val injectMs: Long,
    val uiNodeCount: Int,
)

internal data class PhoneTrajectoryRunSummary(
    val fileName: String,
    val goal: String,
    val model: String,
    val startedTs: Long,
    val success: Boolean?,
    val totalStateMs: Long,
    val totalLlmMs: Long,
    val totalInjectMs: Long,
    val reason: String,
    val steps: List<PhoneTrajectoryStepItem>,
)

@Composable
internal fun PhoneTrajectoryViewerDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var runs by remember { mutableStateOf<List<PhoneTrajectoryRunSummary>?>(null) }
    var selectedRun by remember { mutableStateOf<PhoneTrajectoryRunSummary?>(null) }

    LaunchedEffect(Unit) {
        runs = withContext(Dispatchers.IO) {
            PhoneTrajectoryReader.loadRecentRuns(context.filesDir)
        }
    }

    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (selectedRun == null) "分身操作轨迹" else "轨迹详情 · ${selectedRun!!.goal.take(18)}")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val loaded = runs
                when {
                    loaded == null -> Text("正在读取轨迹…", style = RuntimeTheme.typography.bodySmall)
                    loaded.isEmpty() -> Text(
                        "暂无分身操作轨迹。运行过手机操作任务后，每步耗时与动作会记录在此。",
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                    selectedRun == null -> loaded.forEach { run ->
                        TrajectoryRunCard(run = run, onClick = { selectedRun = run })
                    }
                    else -> {
                        val active = selectedRun!!
                        Text(
                            "模型：${active.model.ifBlank { "默认" }} · 共 ${active.steps.size} 步 · " +
                                "感知 ${active.totalStateMs}ms · 推理 ${active.totalLlmMs}ms · 注入 ${active.totalInjectMs}ms",
                            style = RuntimeTheme.typography.bodySmall,
                            color = RuntimeTheme.colorScheme.onSurfaceVariant,
                        )
                        if (active.reason.isNotBlank()) {
                            Text(active.reason, style = RuntimeTheme.typography.bodySmall)
                        }
                        active.steps.forEach { item ->
                            TrajectoryStepCard(item)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (selectedRun != null) {
                RuntimeTextButton(onClick = { selectedRun = null }) { Text("返回列表") }
            }
            RuntimeTextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun TrajectoryRunCard(run: PhoneTrajectoryRunSummary, onClick: () -> Unit) {
    val timeText = remember(run.startedTs) {
        if (run.startedTs > 0L) SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(run.startedTs)) else run.fileName
    }
    RuntimeCard(modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = run.goal.ifBlank { run.fileName },
                    style = RuntimeTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                StatusBadge(
                    text = when (run.success) {
                        true -> "完成"
                        false -> "未完成"
                        null -> "进行/中断"
                    },
                    color = when (run.success) {
                        true -> RuntimeTheme.colorScheme.primary
                        false -> RuntimeTheme.colorScheme.error
                        null -> RuntimeTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Text(
                text = "$timeText · ${run.steps.size} 步 · 感知 ${run.totalStateMs}ms / 推理 ${run.totalLlmMs}ms / 注入 ${run.totalInjectMs}ms",
                style = RuntimeTheme.typography.bodySmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TrajectoryStepCard(item: PhoneTrajectoryStepItem) {
    RuntimeCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "第 ${item.step} 步 · ${item.actions.joinToString(" -> ").ifBlank { "无动作" }}",
                style = RuntimeTheme.typography.titleSmall,
            )
            Text(
                text = "感知 ${item.stateMs}ms · 推理 ${item.llmMs}ms · 注入 ${item.injectMs}ms · UI 节点 ${item.uiNodeCount}",
                style = RuntimeTheme.typography.labelSmall,
                color = RuntimeTheme.colorScheme.onSurfaceVariant,
            )
            if (item.thought.isNotBlank()) {
                Text(
                    text = item.thought,
                    style = RuntimeTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.outcomes.isNotEmpty()) {
                Text(
                    text = item.outcomes.joinToString(" | "),
                    style = RuntimeTheme.typography.bodySmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal object PhoneTrajectoryReader {
    private val json = Json { ignoreUnknownKeys = true }

    fun loadRecentRuns(filesDir: File, limit: Int = 15): List<PhoneTrajectoryRunSummary> {
        val dir = File(filesDir, "phone-trajectories")
        if (!dir.isDirectory) return emptyList()
        return dir.walkTopDown()
            .filter { it.isFile && it.extension == "jsonl" }
            .sortedByDescending { it.lastModified() }
            .take(limit)
            .mapNotNull(::parseFile)
            .toList()
    }

    internal fun parseFile(file: File): PhoneTrajectoryRunSummary? = runCatching {
        var goal = ""
        var model = ""
        var startedTs = file.lastModified()
        var success: Boolean? = null
        var totalState = 0L
        var totalLlm = 0L
        var totalInject = 0L
        var reason = ""
        val steps = ArrayList<PhoneTrajectoryStepItem>()

        file.useLines(Charsets.UTF_8) { lines ->
            lines.filter { it.isNotBlank() }.forEach { line ->
                val obj: JsonObject = json.parseToJsonElement(line).jsonObject
                when (obj["type"]?.jsonPrimitive?.content) {
                    "start" -> {
                        goal = obj["goal"]?.jsonPrimitive?.content.orEmpty()
                        model = obj["model"]?.jsonPrimitive?.content.orEmpty()
                        startedTs = obj["ts"]?.jsonPrimitive?.longOrNull ?: startedTs
                    }
                    "step" -> {
                        val sMs = obj["state_ms"]?.jsonPrimitive?.longOrNull ?: 0L
                        val lMs = obj["llm_ms"]?.jsonPrimitive?.longOrNull ?: 0L
                        val iMs = obj["inject_ms"]?.jsonPrimitive?.longOrNull ?: 0L
                        totalState += sMs
                        totalLlm += lMs
                        totalInject += iMs
                        steps += PhoneTrajectoryStepItem(
                            step = obj["step"]?.jsonPrimitive?.intOrNull ?: (steps.size + 1),
                            thought = obj["thought"]?.jsonPrimitive?.content.orEmpty(),
                            actions = obj["actions"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                            outcomes = obj["outcomes"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                            stateMs = sMs,
                            llmMs = lMs,
                            injectMs = iMs,
                            uiNodeCount = obj["ui_node_count"]?.jsonPrimitive?.intOrNull ?: 0,
                        )
                    }
                    "finish" -> {
                        success = obj["success"]?.jsonPrimitive?.booleanOrNull
                        totalState = obj["state_ms_total"]?.jsonPrimitive?.longOrNull ?: totalState
                        totalLlm = obj["llm_ms_total"]?.jsonPrimitive?.longOrNull ?: totalLlm
                        totalInject = obj["inject_ms_total"]?.jsonPrimitive?.longOrNull ?: totalInject
                        reason = obj["reason"]?.jsonPrimitive?.content.orEmpty()
                    }
                }
            }
        }
        PhoneTrajectoryRunSummary(
            fileName = file.name,
            goal = goal,
            model = model,
            startedTs = startedTs,
            success = success,
            totalStateMs = totalState,
            totalLlmMs = totalLlm,
            totalInjectMs = totalInject,
            reason = reason,
            steps = steps,
        )
    }.getOrNull()
}
