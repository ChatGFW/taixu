package top.wkbin.taixu.harness.groupchat

/** bot 挂载说明块解析结果：正文与块内附件清单（图片 + 文档）。 */
data class ParsedAttachmentPrompt(
    val userText: String,
    val fileNames: List<String>,
) {
    val imageFileNames: List<String> = fileNames.filter(::isImageFileName)

    /** 非图片附件名；这些在聊天记录里不能静默丢掉。 */
    val documentFileNames: List<String> = fileNames.filterNot(::isImageFileName)
}

private val IMAGE_FILE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "avif", "heic", "heif")

internal fun isImageFileName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in IMAGE_FILE_EXTENSIONS

/**
 * 解析 bot 写给模型的「附件已挂载」块。
 *
 * 块结构固定为：正文 + 空行 + [MOUNT_HEADER] + 若干 `- 名称：/attachments/...` 行，且必须收尾到消息末尾。
 * 只要有一行不符合结构（例如用户在正文里手写了同样的 header），整体判定为非块，原文原样返回，
 * 避免把正文腰斩、也避免把非图片附件名吞掉。
 */
object AttachmentPromptText {
    const val MOUNT_HEADER = "【用户随消息上传的附件（已挂载至沙箱）】"

    private val mountRow = Regex("""^-\s*(.+?)\s*[：:]\s*(/attachments/\S+)$""")

    fun parseMountBlock(raw: String): ParsedAttachmentPrompt? {
        if (!raw.contains(MOUNT_HEADER)) return null
        val lines = raw.lines()
        val headerIndex = lines.indexOfLast { it.trim() == MOUNT_HEADER }
        if (headerIndex < 0) return null
        // header 必须独立成行，且前面是空行或消息开头
        if (headerIndex > 0 && lines[headerIndex - 1].isNotBlank()) return null
        val rows = lines.subList(headerIndex + 1, lines.size).filter(String::isNotBlank)
        if (rows.isEmpty()) return null
        val names = rows.map { row ->
            mountRow.matchEntire(row)?.groupValues?.get(1) ?: return null
        }
        val userText = lines.subList(0, headerIndex).joinToString("\n").trimEnd()
        return ParsedAttachmentPrompt(userText = userText, fileNames = names)
    }
}
