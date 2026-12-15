package top.wkbin.taixu.ui.chat

import top.wkbin.taixu.harness.groupchat.AttachmentPromptText

// These markers also recognize persisted messages after the app language changes.
private val attachmentHeaders = listOf(
    "[附件：已复制并挂载到 Linux 沙箱]\n",
    "[Attachments copied and mounted in the Linux sandbox]\n",
)
private val attachmentHints = listOf(
    "需要通过工具访问时，请使用 base 在上述绝对路径读取；不要使用 Android content:// URI 或宿主机路径。",
    "When tool access is needed, use base to read the absolute paths above. Do not use Android content:// URIs or host paths.",
)
private val attachmentPrompts = setOf(
    "请分析附带的图片：",
    "请分析并处理以下附带的文件：",
    "Analyze the attached images:",
    "Analyze the following attached files:",
)
private val attachmentRow = Regex(
    "^\\d+\\. \\[(图片|文件|Image|File)] (.+) -> (?:Linux 沙箱绝对路径|Linux sandbox absolute path): /.+$",
)

/** Hide composer-generated transport instructions in the transcript, including older messages. */
internal fun userMessageDisplayText(text: String, hasImagePreviews: Boolean): String {
    // bot 会话的挂载说明块：结构完整才裁剪，正文里手写同名 header 时原样保留；
    // 文档附件名不能随裁剪一起消失。
    AttachmentPromptText.parseMountBlock(text)?.let { block ->
        // 有图片预览时图片不必重复列出；没预览时（含 heic/bmp 等不在 IMAGE_TYPES 的图）名字全部保留
        val names = if (hasImagePreviews) block.documentFileNames else block.fileNames
        return (listOf(block.userText) + names)
            .filter(String::isNotBlank)
            .joinToString("\n\n")
    }

    val header = attachmentHeaders.firstOrNull { it in text } ?: return text
    val headerIndex = text.lastIndexOf(header)
    if (headerIndex > 0 && !text.substring(0, headerIndex).endsWith("\n\n")) return text
    val blockStart = headerIndex + header.length
    val hint = attachmentHints.firstOrNull { text.indexOf(it, blockStart) >= 0 } ?: return text
    val hintIndex = text.indexOf(hint, blockStart)
    // 容忍清单行之间夹有「正文提取说明」等非清单行：只收集能匹配的行，不再逐行硬校验
    val rows = text.substring(blockStart, hintIndex).lineSequence()
        .mapNotNull(attachmentRow::matchEntire).toList()
    if (rows.isEmpty()) return text

    val userText = text.substring(0, headerIndex).trimEnd()
        .takeUnless { it in attachmentPrompts }.orEmpty()
    val files = rows.filterNot {
        hasImagePreviews && it.groupValues[1] in setOf("图片", "Image")
    }.map { it.groupValues[2] }
    val trailingText = text.substring(hintIndex + hint.length).trim()
    return (listOf(userText) + files + trailingText)
        .filter(String::isNotBlank).joinToString("\n\n")
}
