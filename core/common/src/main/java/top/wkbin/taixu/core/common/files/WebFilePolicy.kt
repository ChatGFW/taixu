package top.wkbin.taixu.core.common.files

import java.net.URI
import java.util.Locale

/**
 * Web 文件选择 MIME 标准化与跨应用 content URI 隔离校验（净室移植自 dsh-Go `WebFilePolicy`）。
 * 纯解析无 IO 或系统依赖，供 WebView 文件选择与上传边界复核。
 */
object WebFilePolicy {
    private val MIME_REGEX = Regex("""^[a-z0-9!#$&^_.+-]+/([a-z0-9!#$&^_.+-]+|[*])$""")

    fun acceptTypes(
        raw: List<String>,
        extensionToMime: (String) -> String? = { null },
    ): List<String> {
        val types = raw
            .flatMap { it.split(',') }
            .mapNotNull { token ->
                val value = token.trim().lowercase(Locale.ROOT)
                if (value.isEmpty()) null
                else if (value.startsWith('.')) extensionToMime(value.drop(1))?.trim()?.lowercase(Locale.ROOT)
                else value
            }
            .filter { it == "*/*" || MIME_REGEX.matches(it) }
            .distinct()
        return if (types.isEmpty() || "*/*" in types) listOf("*/*") else types
    }

    fun isExternalContentUri(raw: String, appId: String): Boolean {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("content", ignoreCase = true)) return false
        val authority = uri.authority ?: return false
        return authority.isNotEmpty() &&
            authority != appId &&
            !authority.startsWith("$appId.")
    }
}
