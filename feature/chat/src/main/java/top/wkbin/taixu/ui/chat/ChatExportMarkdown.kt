package top.wkbin.taixu.ui.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.koin.core.context.GlobalContext
import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor
import top.wkbin.taixu.feature.chat.R
import top.wkbin.taixu.harness.AssistantText
import top.wkbin.taixu.harness.HarnessMessage
import top.wkbin.taixu.harness.ToolCall
import top.wkbin.taixu.harness.ToolResult
import top.wkbin.taixu.harness.UserMessage
import top.wkbin.taixu.harness.export.ChatReplayArchive
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeButton
import top.wkbin.taixu.ui.components.RuntimeOutlinedButton
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

/** 会话导出 Markdown：消息流折叠为可分享的脱敏 MD 或 TXR1 加密离线回放包。 */
object ChatExportMarkdown {

    fun build(
        messages: List<HarnessMessage>,
        exportedAt: Long,
        redactor: SensitiveDataRedactor? = null,
    ): String {
        val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        val stampFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        fun clean(text: String): String = redactor?.redact(text) ?: text
        return buildString {
            appendLine("# 太墟会话导出")
            appendLine()
            appendLine("- 导出时间：${stampFormat.format(Date(exportedAt))}")
            appendLine("- 消息数：${messages.size}")
            appendLine()
            for (message in messages) {
                when (message) {
                    is UserMessage -> {
                        appendLine("---")
                        appendLine("## [${timeFormat.format(Date(message.createdAt))}] 用户")
                        appendLine()
                        appendLine(clean(message.text.trim()))
                        appendLine()
                    }
                    is AssistantText -> {
                        appendLine("---")
                        appendLine("## [${timeFormat.format(Date(message.createdAt))}] 助手")
                        appendLine()
                        appendLine(clean(message.textContent.toString().trim()))
                        appendLine()
                    }
                    is ToolCall -> {
                        val summary = clean(message.args.toString()).take(SUMMARY_CHARS).trim()
                        appendLine("> 🔧 [${timeFormat.format(Date(message.createdAt))}] 调用工具 `${message.tool.name.lowercase()}` $summary")
                        appendLine()
                    }
                    is ToolResult -> {
                        val firstLine = clean(message.output).lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().take(SUMMARY_CHARS)
                        appendLine("> ↳ ${if (message.success) "✓" else "✗"} $firstLine")
                        appendLine()
                    }
                    else -> Unit
                }
            }
        }.trimEnd() + "\n"
    }

    /** 写入 cacheDir/exports 并返回脱敏 Markdown 文件（FileProvider 分享用）。 */
    fun write(
        context: Context,
        messages: List<HarnessMessage>,
        exportedAt: Long,
        redactor: SensitiveDataRedactor? = null,
    ): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val name = "taixu-export-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(exportedAt)) + ".md"
        return File(dir, name).apply { writeText(build(messages, exportedAt, redactor)) }
    }

    /** 写入零明文泄露 AES-256-GCM 离线回放 HTML（返回文件与独立的 `#k=` 口令）。 */
    fun writeEncryptedReplay(
        context: Context,
        messages: List<HarnessMessage>,
        exportedAt: Long,
        redactor: SensitiveDataRedactor? = null,
    ): Pair<File, String> {
        val pkg = ChatReplayArchive.encrypt(messages, exportedAt, redactor)
        val html = ChatReplayArchive.buildOfflineReplayHtml(pkg, exportedAt)
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val name = "taixu-replay-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(exportedAt)) + ".html"
        return File(dir, name).apply { writeText(html) } to "#k=${pkg.keyBase64Url}"
    }

    private const val SUMMARY_CHARS = 120
}

/** 顶栏导出入口：提供「脱敏 Markdown」与「AES-256-GCM 加密离线回放包（口令分离）」两种零泄露导出。 */
@Composable
internal fun rememberMarkdownExporter(messages: List<HarnessMessage>): () -> Unit {
    val context = LocalContext.current
    val latestMessages by rememberUpdatedState(messages)
    val redactor = remember { runCatching { GlobalContext.getOrNull()?.getOrNull<SensitiveDataRedactor>() }.getOrNull() }
    var showExportChoice by remember { mutableStateOf(false) }

    if (showExportChoice) {
        RuntimeAlertDialog(
            onDismissRequest = { showExportChoice = false },
            title = { Text("安全导出会话") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "两种方式均会自动脱敏 API Key、Bearer Token 与密码字段。",
                        style = RuntimeTheme.typography.bodySmall,
                        color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    )
                    RuntimeButton(
                        onClick = {
                            showExportChoice = false
                            shareExportFile(context, "text/markdown") {
                                ChatExportMarkdown.write(context, latestMessages, System.currentTimeMillis(), redactor)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("导出脱敏 Markdown (.md)") }
                    RuntimeOutlinedButton(
                        onClick = {
                            showExportChoice = false
                            shareExportFile(context, "text/html") {
                                val (file, fragmentKey) = ChatExportMarkdown.writeEncryptedReplay(
                                    context, latestMessages, System.currentTimeMillis(), redactor,
                                )
                                val clip = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                clip?.setPrimaryClip(ClipData.newPlainText("太墟加密回放口令", fragmentKey))
                                Toast.makeText(context, "解密口令已复制（请与 HTML 分开发送）", Toast.LENGTH_LONG).show()
                                file
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("导出加密离线回放 (.html + #k 口令)") }
                }
            },
            confirmButton = {},
            dismissButton = {
                RuntimeTextButton(onClick = { showExportChoice = false }) { Text("取消") }
            },
        )
    }

    return remember { { showExportChoice = true } }
}

private fun shareExportFile(context: Context, mimeType: String, producer: () -> File) {
    runCatching {
        val file = producer()
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.nameWithoutExtension)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, context.getString(R.string.chat_export_chooser)))
    }.onFailure {
        Toast.makeText(context, context.getString(R.string.chat_export_failed), Toast.LENGTH_SHORT).show()
    }
}
