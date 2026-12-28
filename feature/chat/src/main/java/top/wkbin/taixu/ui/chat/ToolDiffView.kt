package top.wkbin.taixu.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import top.wkbin.taixu.core.common.text.safeTake
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.HarnessTool
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.chat.artifact.ArtifactPreviewSheet

@Composable
fun ToolDiffView(
    call: ToolCall,
    result: ToolResult?,
    workspace: String = "",
    onOpenFile: ((projectName: String, relativePath: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = rememberDiffPalette()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .squircleBackground(palette.outerBg, 12.dp)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (call.tool) {
            HarnessTool.EDIT -> EditToolDiff(call, result, workspace, onOpenFile)
            HarnessTool.WRITE -> WriteToolDiff(call, result, workspace, onOpenFile)
            HarnessTool.READ -> ReadToolDiff(call, result, workspace, onOpenFile)
            HarnessTool.BASE -> BaseToolDiff(call, result)
            HarnessTool.PROCESS, HarnessTool.HOST, HarnessTool.DOWNLOAD, HarnessTool.SEARCH_WEB, HarnessTool.FETCH_URL, HarnessTool.MEMORY, HarnessTool.PLAN, HarnessTool.SCRATCHPAD,
            HarnessTool.HISTORY_SEARCH, HarnessTool.HISTORY_READ, HarnessTool.BUILD_SCRIPT, HarnessTool.SUBAGENT, HarnessTool.MCP,
            HarnessTool.LOAD_RULE, HarnessTool.LOAD_SKILL, HarnessTool.COMPRESS, HarnessTool.ASK_USER, HarnessTool.RENDER_SURFACE -> BaseToolDiff(call, result)
        }
    }
}

@Composable
private fun EditToolDiff(
    call: ToolCall,
    result: ToolResult?,
    workspace: String,
    onOpenFile: ((String, String) -> Unit)?,
) {
    val path = call.args["path"]?.jsonPrimitive?.content.orEmpty()
    val oldText = call.args["oldText"]?.jsonPrimitive?.content.orEmpty()
    val newText = call.args["newText"]?.jsonPrimitive?.content.orEmpty()
    val opsPreview = remember(call.args) { hashlineOpsPreviewLines(call.args) }

    // 顶部路径与在编辑器中打开/产物预览按钮
    FilePathHeader(path = path, workspace = workspace, onOpenFile = onOpenFile, previewContent = newText.ifEmpty { oldText })
    HashlineOpsLabel(call.args)

    // 优先渲染 harness 侧生成的精确 Unified Diff（反映真实命中区间与缩进重排）；
    // 旧数据或写入失败时回退到按参数粗渲染；Hashline 无 old/new 时展示 ops 预览。
    val unifiedDiff = result?.takeIf { it.success }?.metadata?.get("diff")
    if (!unifiedDiff.isNullOrBlank()) {
        UnifiedDiffLines(unifiedDiff)
    } else if (opsPreview.isNotEmpty() && oldText.isEmpty() && newText.isEmpty()) {
        HashlineOpsColumn(opsPreview)
    } else {
        val palette = rememberDiffPalette()
        val oldLines = remember(oldText) { if (oldText.isEmpty()) emptyList() else oldText.split('\n') }
        val newLines = remember(newText) { if (newText.isEmpty()) emptyList() else newText.split('\n') }

        DiffScrollColumn {
            itemsIndexed(oldLines, key = { index, _ -> "old-$index" }) { _, line ->
                DiffLine(text = "- $line", background = palette.removedBg, foreground = palette.removedFg)
            }
            itemsIndexed(newLines, key = { index, _ -> "new-$index" }) { _, line ->
                DiffLine(text = "+ $line", background = palette.addedBg, foreground = palette.addedFg)
            }
        }
    }

    // 执行状态提示
    result?.let {
        if (!it.success) {
            Text(
                text = it.output,
                style = RuntimeTheme.typography.bodySmall,
                color = RuntimeTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun UnifiedDiffLines(diff: String) {
    val palette = rememberDiffPalette()
    val lines = remember(diff) { diff.split('\n').filter { it.isNotEmpty() } }
    DiffScrollColumn {
        itemsIndexed(lines, key = { index, _ -> "diff-$index" }) { _, line ->
            val (background, foreground) = when {
                line.startsWith("+++") || line.startsWith("---") -> palette.headerBg to palette.headerFg
                line.startsWith("@@") -> palette.hunkBg to palette.hunkFg
                line.startsWith("+") -> palette.addedBg to palette.addedFg
                line.startsWith("-") -> palette.removedBg to palette.removedFg
                else -> palette.codeBg to palette.codeMutedFg
            }
            DiffLine(text = line, background = background, foreground = foreground)
        }
    }
}
@Composable
internal fun DiffLine(text: String, background: Color, foreground: Color) {
    Text(
        text = text,
        color = foreground,
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        modifier = Modifier
            .fillMaxWidth()
            .background(background)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun WriteToolDiff(
    call: ToolCall,
    result: ToolResult?,
    workspace: String,
    onOpenFile: ((String, String) -> Unit)?,
) {
    val path = call.args["path"]?.jsonPrimitive?.content.orEmpty()
    val content = call.args["content"]?.jsonPrimitive?.content.orEmpty()

    FilePathHeader(path = path, workspace = workspace, onOpenFile = onOpenFile, previewContent = content)

    val lineCount = remember(content) { content.count { it == '\n' } + 1 }
    Text(
        text = stringResource(R.string.chat_full_file_write, lineCount, content.length),
        style = RuntimeTheme.typography.labelSmall,
        color = RuntimeTheme.colorScheme.onSurfaceVariant,
    )

    val palette = rememberDiffPalette()
    val preview = content.lines().take(10).joinToString("\n") +
        if (lineCount > 10) stringResource(R.string.chat_total_lines, lineCount) else ""

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .squircleBackground(palette.codeBg, 8.dp)
            .horizontalScroll(rememberScrollState())
            .padding(8.dp),
    ) {
        Text(
            text = preview,
            color = palette.codeFg,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
    }

    result?.let {
        if (!it.success) {
            Text(it.output, style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.error)
        }
    }
}

@Composable
private fun ReadToolDiff(
    call: ToolCall,
    result: ToolResult?,
    workspace: String,
    onOpenFile: ((String, String) -> Unit)?,
) {
    val path = call.args["path"]?.jsonPrimitive?.content.orEmpty()
    FilePathHeader(path = path, workspace = workspace, onOpenFile = onOpenFile, previewContent = result?.output)

    val palette = rememberDiffPalette()
    result?.let { res ->
        if (res.success) {
            val preview = res.output.lines().take(8).joinToString("\n") +
                if (res.output.lines().size > 8) stringResource(R.string.chat_characters_read, res.output.length) else ""
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleBackground(palette.codeBg, 8.dp)
                    .horizontalScroll(rememberScrollState())
                    .padding(8.dp),
            ) {
                Text(
                    text = preview,
                    color = palette.codeMutedFg,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.5.sp,
                    lineHeight = 16.5.sp,
                )
            }
        } else {
            Text(res.output, style = RuntimeTheme.typography.bodySmall, color = RuntimeTheme.colorScheme.error)
        }
    }
}

@Composable
private fun BaseToolDiff(
    call: ToolCall,
    result: ToolResult?,
) {
    val palette = rememberDiffPalette()
    val command = call.args["command"]?.jsonPrimitive?.content
        ?: call.args["cmd"]?.jsonPrimitive?.content
        ?: call.args["text"]?.jsonPrimitive?.content
        ?: call.args.toString()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .squircleBackground(palette.codeBg, 8.dp)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("$", color = palette.addedFg, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(command, color = palette.codeFg, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
    }

    result?.let { res ->
        val output = res.output.trim()
        if (output.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .squircleBackground(palette.codeBg, 8.dp)
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
            ) {
                Text(
                    text = output.safeTake(2000) + if (output.length > 2000) stringResource(R.string.chat_output_truncated) else "",
                    color = if (res.success) palette.codeFg else palette.removedFg,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
    }
}

@Composable
private fun FilePathHeader(
    path: String,
    workspace: String,
    onOpenFile: ((String, String) -> Unit)?,
    previewContent: String? = null,
) {
    val context = LocalContext.current
    var showPreviewSheet by remember { mutableStateOf(false) }

    val defaultFileName = remember(path) {
        val raw = path.substringAfterLast('/')
        if (raw.isNotBlank()) raw else "file.txt"
    }
    val extension = remember(path) { path.substringAfterLast('.', "").lowercase() }
    val mimeType = remember(extension) {
        when (extension) {
            "md", "markdown" -> "text/markdown"
            "json" -> "application/json"
            "html", "htm" -> "text/html"
            "xml" -> "application/xml"
            "csv" -> "text/csv"
            "txt", "kt", "java", "py", "c", "cpp", "h", "rs", "go", "js", "ts", "sh", "yaml", "yml", "gradle" -> "text/plain"
            else -> "text/plain"
        }
    }

    // SAF 外部目录导出选择器
    val exportDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(mimeType),
    ) { uri ->
        if (uri != null && previewContent != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    output.write(previewContent.toByteArray(Charsets.UTF_8))
                    output.flush()
                } ?: error("无法打开目标文件流")
            }.onSuccess {
                Toast.makeText(context, context.getString(R.string.chat_artifact_export_success), Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, context.getString(R.string.chat_artifact_export_failed, err.message ?: ""), Toast.LENGTH_SHORT).show()
            }
        }
    }

    if (showPreviewSheet && !previewContent.isNullOrEmpty()) {
        ArtifactPreviewSheet(
            title = path.substringAfterLast('/'),
            content = previewContent,
            relativePath = path,
            workspace = workspace,
            onDismiss = { showPreviewSheet = false },
        )
    }

    val palette = rememberDiffPalette()
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.weight(1f, fill = false),
        ) {
            RuntimeIcon(RuntimeIconName.File, Modifier.size(15.dp), tint = palette.codeMutedFg)
            Text(
                text = path,
                style = RuntimeTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                color = palette.codeFg,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val projectName = remember(workspace, path) {
            when {
                workspace.startsWith("/workspace/") -> workspace.removePrefix("/workspace/").substringBefore('/')
                path.startsWith("/workspace/") -> path.removePrefix("/workspace/").substringBefore('/')
                else -> ""
            }
        }
        val relativePath = remember(workspace, path, projectName) {
            when {
                path.startsWith("/workspace/$projectName/") -> path.removePrefix("/workspace/$projectName/")
                path.startsWith("/workspace/") -> path.substringAfter("/workspace/")
                path.startsWith("/") -> path.removePrefix("/")
                else -> path
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!previewContent.isNullOrEmpty()) {
                DiffActionChip(RuntimeIconName.Document, stringResource(R.string.chat_artifact_preview), palette.chipBg, palette.chipFg) {
                    showPreviewSheet = true
                }
                DiffActionChip(RuntimeIconName.Download, stringResource(R.string.chat_artifact_export_short), palette.chipBg, palette.chipFg) {
                    exportDocumentLauncher.launch(defaultFileName)
                }
            }
            if (projectName.isNotBlank() && onOpenFile != null) {
                DiffActionChip(RuntimeIconName.Code, stringResource(R.string.chat_open_editor), palette.editorChipBg, palette.editorChipFg) {
                    onOpenFile(projectName, relativePath)
                }
            }
        }
    }
}
