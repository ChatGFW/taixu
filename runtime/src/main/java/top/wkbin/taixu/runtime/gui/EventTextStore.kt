package top.wkbin.taixu.runtime.gui

import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 窗口事件文本延迟解析缓存（净室移植自 dsh-Go `EventTextStore`）：
 *
 * 部分 OEM 控件（如计算器显示框、自定义 EditText）在 `AccessibilityNodeInfo.text` 中返回空串，
 * 真实显示内容只随 `TYPE_VIEW_TEXT_CHANGED` / `TYPE_VIEW_TEXT_SELECTION_CHANGED` 发出。
 * 主线程仅做轻量事件拷贝与入队，由抓取节点树的工作线程按需拉取并解析对应 `windowId` 的最新文本。
 */
internal class EventTextStore<E : Any, K : Any>(
    private val windowOf: (E) -> Int,
    private val sourceOf: (E) -> K?,
) {
    private class Pending<E>(val event: E, val text: String, val seq: Long)
    private class Known(val window: Int, val text: String)

    private val lock = Any()
    private val resolving = Any()
    private var seq = 0L
    private val pending = ArrayDeque<Pending<E>>()
    private val lostAt = HashMap<Int, Long>()
    private val known = object : LinkedHashMap<K, Known>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Known>?): Boolean =
            size > MAX_KNOWN
    }

    /** 记录事件文本；空文本同样覆盖旧值，避免清空输入框后残留历史文字。 */
    fun add(event: E, text: String) = synchronized(lock) {
        pending.addLast(Pending(event, text, ++seq))
        while (pending.size > MAX_PENDING) {
            val lost = pending.removeFirst()
            val window = windowOf(lost.event)
            known.values.removeAll { it.window == window }
            lostAt[window] = lost.seq
        }
    }

    fun text(key: K, window: Int): String? = synchronized(resolving) {
        val batch = synchronized(lock) {
            val out = pending.filter { windowOf(it.event) == window }
            if (out.isNotEmpty()) pending.removeAll { windowOf(it.event) == window }
            out
        }
        for (item in batch) {
            val source = sourceOf(item.event) ?: continue
            synchronized(lock) {
                if (item.seq > (lostAt[window] ?: 0L)) {
                    known[source] = Known(window, item.text)
                }
            }
        }
        synchronized(lock) { known[key]?.text }
    }

    fun clear() = synchronized(lock) {
        pending.clear()
        lostAt.clear()
        known.clear()
    }

    private companion object {
        const val MAX_PENDING = 32
        const val MAX_KNOWN = 64
    }
}

internal object AccessibilityEventTextCache {
    private val store = EventTextStore<AccessibilityEvent, AccessibilityNodeInfo>(
        windowOf = { it.windowId },
        sourceOf = { event ->
            runCatching {
                @Suppress("DEPRECATION")
                if (Build.VERSION.SDK_INT >= 33) event.getSource(0) else event.source
            }.getOrNull()
        },
    )

    fun record(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        ) return
        if (event.isPassword) return
        @Suppress("DEPRECATION")
        val copy = if (Build.VERSION.SDK_INT >= 30) {
            AccessibilityEvent(event)
        } else {
            AccessibilityEvent.obtain(event)
        }
        store.add(copy, event.text.joinToString(""))
    }

    fun textFor(node: AccessibilityNodeInfo): String? {
        if (node.isPassword) return null
        return store.text(node, node.windowId)
    }

    fun clear() = store.clear()
}
