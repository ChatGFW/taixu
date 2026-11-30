package top.wkbin.taixu.ui.workflow.hud

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.RoundedCorner
import android.view.View
import android.view.WindowManager
import androidx.annotation.RequiresApi
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 工作流 / 手机操控运行期的屏幕边缘流光提示窗口。
 *
 * - 独立全屏 `FLAG_NOT_TOUCHABLE or FLAG_NOT_FOCUSABLE` 浮层，不拦截任何手势与焦点；
 * - Android 13+ 使用 AGSL [RuntimeShader] 绘制双束旋转流光边框；低版本回退平滑渐变描边；
 * - 截图或触摸注入期间通过 [setHidden] 瞬时隐藏，避免进入 `uiautomator` 节点或视觉截图。
 */
internal class WorkflowEdgeBeam(
    context: Context,
    private val windowManager: WindowManager,
) {
    private val beamView = BeamView(context)
    private var attached = false
    private var active = false
    private var paused = false
    private var hidden = false
    private var scheduled = false
    private var startUptimeMs = 0L

    private val layoutParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        },
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setFitInsetsTypes(0)
        }
        title = "TaiXuWorkflowEdgeBeam"
    }

    private val frameCallback = Choreographer.FrameCallback { onFrame() }

    fun update(active: Boolean, paused: Boolean, hidden: Boolean) {
        this.active = active
        this.paused = paused
        this.hidden = hidden
        if (!active) {
            detach()
            return
        }
        attach()
        beamView.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        if (!hidden) scheduleFrame()
    }

    private fun attach() {
        if (attached) return
        startUptimeMs = SystemClock.uptimeMillis()
        runCatching {
            windowManager.addView(beamView, layoutParams)
            attached = true
        }
    }

    fun detach() {
        if (!attached) return
        scheduled = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        runCatching { windowManager.removeViewImmediate(beamView) }
        attached = false
    }

    private fun scheduleFrame() {
        if (!attached || scheduled || hidden) return
        scheduled = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun onFrame() {
        scheduled = false
        if (!attached || !active || hidden) return
        val elapsedSec = ((SystemClock.uptimeMillis() - startUptimeMs).coerceAtLeast(0L)) / 1000f
        beamView.updatePhase(elapsedSec, paused)
        if (!paused) scheduleFrame()
    }

    private class BeamView(context: Context) : View(context) {
        private var phaseSec = 0f
        private var paused = false
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            maskFilter = BlurMaskFilter(18f, BlurMaskFilter.Blur.NORMAL)
        }
        private val borderPath = Path()
        private val rect = RectF()
        private val shaderHelper: AgslHelper? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) AgslHelper() else null

        fun updatePhase(sec: Float, pausedState: Boolean) {
            phaseSec = sec
            paused = pausedState
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val density = resources.displayMetrics.density
            val strokePx = 3.2f * density
            val inset = strokePx * 0.5f
            val corner = cornerRadiusPx(density)
            rect.set(inset, inset, w - inset, h - inset)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shaderHelper != null) {
                shaderHelper.draw(canvas, rect, corner, w, h, strokePx, phaseSec, paused)
                return
            }

            borderPath.reset()
            borderPath.addRoundRect(rect, corner, corner, Path.Direction.CW)
            val pulse = if (paused) 0.45f else 0.72f + 0.25f * sin(phaseSec * 2.1f)
            val shift = (phaseSec * 0.5f) % 1f
            val sweep = SweepGradient(
                w / 2f,
                h / 2f,
                intArrayOf(
                    Color.argb((220 * pulse).toInt(), 92, 164, 255),
                    Color.argb((240 * pulse).toInt(), 126, 232, 250),
                    Color.argb((190 * pulse).toInt(), 167, 139, 250),
                    Color.argb((220 * pulse).toInt(), 92, 164, 255),
                ),
                floatArrayOf(0f, (0.33f + shift) % 1f, (0.66f + shift) % 1f, 1f).sortedArray(),
            )
            glowPaint.strokeWidth = strokePx * 2.4f
            glowPaint.shader = sweep
            canvas.drawPath(borderPath, glowPaint)

            strokePaint.strokeWidth = strokePx
            strokePaint.shader = sweep
            canvas.drawPath(borderPath, strokePaint)
        }

        private fun cornerRadiusPx(density: Float): Float {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val r = rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius
                if (r != null && r > 0) return r.toFloat()
            }
            return min(28f * density, min(width, height) * 0.08f)
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private class AgslHelper {
        private val shader = RuntimeShader(AGSL_SOURCE)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()

        fun draw(
            canvas: Canvas,
            rect: RectF,
            corner: Float,
            width: Float,
            height: Float,
            strokePx: Float,
            phaseSec: Float,
            paused: Boolean,
        ) {
            shader.setFloatUniform("uSize", width, height)
            shader.setFloatUniform("uTime", if (paused) 0f else phaseSec)
            shader.setFloatUniform("uAlpha", if (paused) 0.45f else 0.92f)
            shader.setFloatUniform("uBand", strokePx * 4.5f)
            paint.shader = shader
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = strokePx * 3.5f
            path.reset()
            path.addRoundRect(rect, corner, corner, Path.Direction.CW)
            canvas.drawPath(path, paint)
        }

        companion object {
            private const val AGSL_SOURCE = """
                uniform float2 uSize;
                uniform float uTime;
                uniform float uAlpha;
                uniform float uBand;

                half4 main(float2 fragCoord) {
                    float2 center = uSize * 0.5;
                    float2 rel = fragCoord - center;
                    float angle = atan(rel.y, rel.x);
                    float beamA = 0.5 + 0.5 * cos(angle - uTime * 2.2);
                    float beamB = 0.5 + 0.5 * cos(angle + 3.14159 - uTime * 2.2);
                    float energy = pow(max(beamA, beamB * 0.85), 3.0);
                    float breath = 0.72 + 0.28 * sin(uTime * 2.4);
                    half3 c1 = half3(0.36, 0.64, 1.0);
                    half3 c2 = half3(0.55, 0.90, 0.98);
                    half3 col = mix(c1, c2, energy);
                    float alpha = clamp((0.30 + 0.70 * energy) * breath * uAlpha, 0.0, 1.0);
                    return half4(col * alpha, alpha);
                }
            """
        }
    }
}
