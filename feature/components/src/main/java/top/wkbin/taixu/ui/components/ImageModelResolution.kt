package top.wkbin.taixu.ui.components

import java.io.File

/**
 * 把 markdown / 聊天消息 / 附件里的图片源归一化成 Coil 可加载的 data model。
 *
 * - `file://` 前缀与 `/` 开头的绝对路径 → [File]（Coil 的 FileFetcher 直接读盘）
 * - `http(s)://`、`data:image/...`、`content://` 等 → 原样交给 Coil 对应的 Fetcher
 *
 * 缩略图与全屏看图必须共用这一份判定，否则会出现「缩略图出图、点开放大黑屏」。
 */
fun resolveImageModel(source: String): Any {
    val trimmed = source.trim()
    return when {
        trimmed.startsWith("file://", ignoreCase = true) ->
            File(trimmed.substring("file://".length))
        trimmed.startsWith("/") -> File(trimmed)
        else -> trimmed
    }
}
