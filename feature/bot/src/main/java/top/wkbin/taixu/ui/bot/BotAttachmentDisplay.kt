package top.wkbin.taixu.ui.bot

import top.wkbin.taixu.harness.groupchat.AttachmentPromptText

/** bot 侧写给模型的附件挂载说明块；UI 展示时整段裁掉，只留用户真正输入的文字。 */
internal fun botDisplayText(raw: String): String =
    AttachmentPromptText.parseMountBlock(raw)?.userText ?: raw

/** 块内的非图片附件名：以附件条目形式展示，不能在裁剪正文时被一起吞掉。 */
internal fun botDocumentAttachmentNames(raw: String): List<String> =
    AttachmentPromptText.parseMountBlock(raw)?.documentFileNames.orEmpty()
