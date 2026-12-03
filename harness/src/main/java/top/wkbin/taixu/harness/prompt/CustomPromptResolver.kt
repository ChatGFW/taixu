package top.wkbin.taixu.harness.prompt

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

private data class CachedCustomPrompt(val source: String, val lastUserText: String, val resolved: String)

private val customPromptCache = ConcurrentHashMap<String, CachedCustomPrompt>()

/**
 * 解析自定义提示词的动态宏，并在同一会话、同一模板、同一最近用户输入内冻结结果。
 * 否则工具轮之间每轮重算 `{{cur_time}}` 会让首条 system 消息逐秒变化，前缀缓存全部失效。
 */
internal fun resolveCustomPrompt(
    sessionId: String,
    source: String,
    lastUserText: String,
    context: Context,
    modelId: String,
    charName: String,
    userName: String,
): String {
    val cached = customPromptCache[sessionId]
    if (cached != null && cached.source == source && cached.lastUserText == lastUserText) return cached.resolved
    val resolved = PromptVariableResolver.resolve(source, context, modelId, modelId, charName, userName)
    if (customPromptCache.size > 64) customPromptCache.clear()
    customPromptCache[sessionId] = CachedCustomPrompt(source, lastUserText, resolved)
    return resolved
}
