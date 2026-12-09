package top.wkbin.taixu.runtime.gui.ocr

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import java.lang.reflect.Method
import java.util.concurrent.TimeUnit

/**
 * 端侧本地 OCR 引擎注册中心与开关持久化。
 *
 * 优先使用宿主显式注册的自定义引擎，其次自动探测打包进 APK 的 ML Kit 中文/拉丁文端侧识别器；
 * 两者均不可用时退回 [NoLocalOcr]，确保离线无模型环境下零崩溃且状态可观测。
 */
object GuiLocalOcrRegistry {
    private const val PREFS_NAME = "taixu_gui_local_ocr"
    private const val KEY_ENABLED = "enabled"

    @Volatile
    private var customBackend: GuiLocalOcr? = null

    @Volatile
    private var enabled: Boolean = true

    private val mlKitBackend: GuiLocalOcr? by lazy {
        ReflectiveMlKitOcrBackend.createIfAvailable()
    }

    fun initialize(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        enabled = prefs.getBoolean(KEY_ENABLED, true)
    }

    fun isEnabled(): Boolean = enabled

    fun setEnabled(context: Context, value: Boolean) {
        enabled = value
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, value)
            .apply()
    }

    fun register(backend: GuiLocalOcr?) {
        customBackend = backend
    }

    fun activeBackend(): GuiLocalOcr {
        if (!enabled) return DisabledLocalOcr
        return customBackend ?: mlKitBackend ?: NoLocalOcr
    }

    fun statusSummary(): String {
        if (!enabled) return "已关闭端侧本地文字识别兜底"
        customBackend?.let { backend ->
            return "已启用自定义后端：${backend.displayName}"
        }
        mlKitBackend?.let { backend ->
            return "已就绪：${backend.displayName}（纯端侧离线运行）"
        }
        return "未安装端侧 OCR 后端（自绘页面将依赖云端视觉模型；可通过构建参数启用 ML Kit）"
    }
}

private object DisabledLocalOcr : GuiLocalOcr {
    override val id: String = "disabled"
    override val displayName: String = "已关闭"
    override val unavailableReason: GuiLocalOcrResult.Reason = GuiLocalOcrResult.Reason.DISABLED

    override fun recognize(
        bitmap: Bitmap,
        deadlineUptimeMs: Long,
        cancelled: () -> Boolean,
    ): GuiLocalOcrResult = GuiLocalOcrResult.Unavailable(GuiLocalOcrResult.Reason.DISABLED)
}

/**
 * 反射加载可选的 ML Kit Text Recognition（支持 ChineseTextRecognizerOptions 或默认拉丁 Options），
 * 使默认离线构建不强绑额外 AAR，同时启用 `-PTAIXU_BUNDLE_MLKIT_OCR=true` 后开箱即用。
 */
internal class ReflectiveMlKitOcrBackend private constructor(
    private val recognizer: Any,
    private val processMethod: Method,
    private val fromBitmapMethod: Method,
    private val tasksAwaitMethod: Method,
    private val getTextBlocksMethod: Method,
    private val getLinesMethod: Method,
    private val getTextMethod: Method,
    private val getBoundingBoxMethod: Method,
    private val getConfidenceMethod: Method?,
    override val displayName: String,
) : GuiLocalOcr {
    override val id: String = "mlkit"
    override val unavailableReason: GuiLocalOcrResult.Reason? = null

    override fun recognize(
        bitmap: Bitmap,
        deadlineUptimeMs: Long,
        cancelled: () -> Boolean,
    ): GuiLocalOcrResult = GuiLocalOcrBoundary.read(
        requested = true,
        privacyAllowed = true,
        width = bitmap.width,
        height = bitmap.height,
        deadlineUptimeMs = deadlineUptimeMs,
        clock = SystemClock::elapsedRealtime,
        cancelled = cancelled,
    ) {
        val remainMs = (deadlineUptimeMs - SystemClock.elapsedRealtime()).coerceAtLeast(1L)
        val inputImage = fromBitmapMethod.invoke(null, bitmap, 0)
        val task = processMethod.invoke(recognizer, inputImage)
        val visionText = tasksAwaitMethod.invoke(null, task, remainMs, TimeUnit.MILLISECONDS)
            ?: return@read GuiLocalOcrResult.Failed(GuiLocalOcrResult.Failure.ENGINE)

        val blocks = (getTextBlocksMethod.invoke(visionText) as? List<*>) ?: emptyList<Any?>()
        val out = ArrayList<GuiLocalOcrResult.Line>(32)
        for (block in blocks) {
            if (block == null) continue
            val lines = (getLinesMethod.invoke(block) as? List<*>) ?: continue
            for (line in lines) {
                if (line == null) continue
                val text = (getTextMethod.invoke(line) as? String)?.trim().orEmpty()
                val rect = getBoundingBoxMethod.invoke(line) as? android.graphics.Rect ?: continue
                if (text.isEmpty() || rect.isEmpty) continue
                val conf = (getConfidenceMethod?.invoke(line) as? Float)
                    ?.takeIf { it.isFinite() && it in 0f..1f }
                out += GuiLocalOcrResult.Line(
                    text = text,
                    left = rect.left,
                    top = rect.top,
                    right = rect.right,
                    bottom = rect.bottom,
                    confidence = conf,
                )
            }
        }
        GuiLocalOcrResult.Recognized(out)
    }

    companion object {
        fun createIfAvailable(): GuiLocalOcr? = runCatching {
            val textRecognitionCls = Class.forName("com.google.mlkit.vision.text.TextRecognition")
            val optionsInterface = Class.forName("com.google.mlkit.vision.text.TextRecognizerOptionsInterface")
            val (options, label) = createOptions()
            val getClient = textRecognitionCls.getMethod("getClient", optionsInterface)
            val recognizer = getClient.invoke(null, options) ?: return@runCatching null

            val inputImageCls = Class.forName("com.google.mlkit.vision.common.InputImage")
            val fromBitmap = inputImageCls.getMethod("fromBitmap", Bitmap::class.java, Int::class.javaPrimitiveType)
            val recognizerCls = recognizer.javaClass
            val process = recognizerCls.getMethod("process", inputImageCls)

            val tasksCls = Class.forName("com.google.android.gms.tasks.Tasks")
            val taskCls = Class.forName("com.google.android.gms.tasks.Task")
            val awaitMethod = tasksCls.getMethod("await", taskCls, Long::class.javaPrimitiveType, TimeUnit::class.java)

            val visionTextCls = Class.forName("com.google.mlkit.vision.text.Text")
            val blockCls = Class.forName("com.google.mlkit.vision.text.Text\$TextBlock")
            val lineCls = Class.forName("com.google.mlkit.vision.text.Text\$Line")
            val getTextBlocks = visionTextCls.getMethod("getTextBlocks")
            val getLines = blockCls.getMethod("getLines")
            val getText = lineCls.getMethod("getText")
            val getBoundingBox = lineCls.getMethod("getBoundingBox")
            val getConfidence = runCatching { lineCls.getMethod("getConfidence") }.getOrNull()

            ReflectiveMlKitOcrBackend(
                recognizer = recognizer,
                processMethod = process,
                fromBitmapMethod = fromBitmap,
                tasksAwaitMethod = awaitMethod,
                getTextBlocksMethod = getTextBlocks,
                getLinesMethod = getLines,
                getTextMethod = getText,
                getBoundingBoxMethod = getBoundingBox,
                getConfidenceMethod = getConfidence,
                displayName = label,
            )
        }.getOrNull()

        private fun createOptions(): Pair<Any, String> {
            val chineseBuilder = runCatching {
                val cls = Class.forName("com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions\$Builder")
                val builder = cls.getConstructor().newInstance()
                cls.getMethod("build").invoke(builder)!!
            }.getOrNull()
            if (chineseBuilder != null) return chineseBuilder to "ML Kit 中英文文字识别"
            val latinCls = Class.forName("com.google.mlkit.vision.text.latin.TextRecognizerOptions")
            val defaultOptions = latinCls.getField("DEFAULT_OPTIONS").get(null)!!
            return defaultOptions to "ML Kit 拉丁文字识别"
        }
    }
}
