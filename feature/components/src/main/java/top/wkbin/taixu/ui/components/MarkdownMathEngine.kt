package top.wkbin.taixu.ui.components

import android.content.Context
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import io.ratex.DisplayItem
import io.ratex.DisplayList
import io.ratex.RaTeXColor
import io.ratex.RaTeXEngine
import io.ratex.RaTeXException
import io.ratex.RaTeXFontLoader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun interface MathLayoutEngine {
    fun layout(latex: String, displayMode: Boolean): DisplayList?
}

/**
 * RaTeX 原生排版桥接。
 *
 * 传入全透明色作为默认颜色哨兵（`a == 0f`），使解析产出的 [DisplayList] 只与公式文本和
 * `displayMode` 相关，可跨深浅色主题、正文/标题/引用/思考语气直接缓存复用；绘制前再将
 * 哨兵颜色绑定为当前上下文墨色，同时保留公式内显式 `\color` 指定的颜色。
 */
internal object RaTeXMathLayoutEngine : MathLayoutEngine {
    private const val SENTINEL_TRANSPARENT_ARGB = 0
    private val nativeUnavailable = AtomicBoolean(false)

    override fun layout(latex: String, displayMode: Boolean): DisplayList? {
        val normalized = latex.trim()
        if (normalized.isEmpty() || '\u0000' in normalized || nativeUnavailable.get()) return null
        return try {
            RaTeXEngine.parseBlocking(
                latex = normalized,
                displayMode = displayMode,
                color = SENTINEL_TRANSPARENT_ARGB,
            )
        } catch (_: RaTeXException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: LinkageError) {
            // Robolectric / 纯 JVM 单测环境无 native .so 时优雅降级为文本显示。
            nativeUnavailable.compareAndSet(false, true)
            null
        }
    }
}

internal val markdownMathLayoutCache = MarkdownMathLayoutCache()

/**
 * 进程内有界公式布局缓存（同时缓存命中与解析失败结果，避免流式重扫重复调用 JNI）。
 */
internal class MarkdownMathLayoutCache(
    private val engine: MathLayoutEngine = RaTeXMathLayoutEngine,
    private val maxEntries: Int = 256,
    private val maxCacheableChars: Int = 4_096,
) {
    init {
        require(maxEntries > 0 && maxCacheableChars > 0)
    }

    private data class Key(val latex: String, val displayMode: Boolean)

    private sealed interface Entry {
        data class Hit(val displayList: DisplayList) : Entry
        data object Miss : Entry
    }

    private val lock = Any()
    private val map = object : LinkedHashMap<Key, Entry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Entry>?): Boolean =
            size > maxEntries
    }

    fun layout(latex: String, displayMode: Boolean): DisplayList? {
        val trimmed = latex.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.length > maxCacheableChars) {
            return engine.layout(trimmed, displayMode)
        }
        val key = Key(trimmed, displayMode)
        synchronized(lock) {
            when (val cached = map[key]) {
                is Entry.Hit -> return cached.displayList
                Entry.Miss -> return null
                null -> Unit
            }
        }
        val computed = engine.layout(trimmed, displayMode)
        val entry = if (computed != null) Entry.Hit(computed) else Entry.Miss
        synchronized(lock) {
            map[key] = entry
        }
        return computed
    }

    fun clear() {
        synchronized(lock) { map.clear() }
    }
}

internal fun DisplayList.bindDefaultColor(defaultColor: Color): DisplayList {
    if (items.isEmpty()) return this
    val fallback = RaTeXColor(
        r = defaultColor.red,
        g = defaultColor.green,
        b = defaultColor.blue,
        a = defaultColor.alpha,
    )
    val mapped = items.map { item ->
        when (item) {
            is DisplayItem.GlyphPath -> item.copy(color = item.color.resolveWith(fallback))
            is DisplayItem.Line -> item.copy(color = item.color.resolveWith(fallback))
            is DisplayItem.Rect -> item.copy(color = item.color.resolveWith(fallback))
            is DisplayItem.Path -> item.copy(color = item.color.resolveWith(fallback))
        }
    }
    return copy(items = mapped)
}

private fun RaTeXColor.resolveWith(fallback: RaTeXColor): RaTeXColor = when {
    a <= 0f -> fallback
    fallback.a >= 0.999f -> this
    else -> copy(a = (a * fallback.a).coerceIn(0f, 1f))
}

internal object RaTeXFontRegistry {
    private const val ASSET_FONT_DIR = "fonts"
    private val SUPPLEMENTAL_FONTS = listOf(
        "Caligraphic-Bold" to "KaTeX_Caligraphic-Bold.ttf",
    )

    private val loaded = AtomicBoolean(false)
    private val loadLock = Any()
    private val supplementalCache = ConcurrentHashMap<String, Typeface>()
    private val readyState = mutableStateOf(false)

    @Composable
    fun rememberFontsReady(): Boolean {
        val ready by readyState
        if (ready) return true
        val appContext = LocalContext.current.applicationContext
        LaunchedEffect(appContext) {
            if (!loaded.get()) {
                withContext(Dispatchers.IO) {
                    ensureLoadedBlocking(appContext)
                }
            }
            if (loaded.get()) readyState.value = true
        }
        return ready
    }

    fun ensureLoadedBlocking(context: Context) {
        if (loaded.get()) return
        synchronized(loadLock) {
            if (loaded.get()) return
            val appContext = context.applicationContext ?: context
            runCatching { RaTeXFontLoader.ensureLoaded(appContext, ASSET_FONT_DIR) }
            for ((fontId, fileName) in SUPPLEMENTAL_FONTS) {
                runCatching {
                    Typeface.createFromAsset(appContext.assets, "$ASSET_FONT_DIR/$fileName")
                }.getOrNull()?.let { typeface ->
                    supplementalCache[fontId] = typeface
                }
            }
            loaded.set(true)
        }
    }

    fun resolveTypeface(fontId: String): Typeface? =
        runCatching { RaTeXFontLoader.getTypeface(fontId) }.getOrNull()
            ?: supplementalCache[fontId]
            ?: Typeface.DEFAULT
}
