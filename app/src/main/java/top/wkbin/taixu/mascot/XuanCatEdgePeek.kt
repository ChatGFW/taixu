package top.wkbin.taixu.mascot

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Handler
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import kotlin.random.Random

/**
 * 贴边半隐态下的周期探头控制器（净室移植自 dsh-Go `EdgePeek`）：
 * 贴边收起后每隔 8–20 秒探头张望片刻再轻柔缩回，避免桌宠长时间僵在屏边。
 */
internal class XuanCatEdgePeek(
    private val main: Handler,
    private val canPeek: () -> Boolean,
    private val onProgress: (Float) -> Unit,
    private val random: Random = Random.Default,
) {
    private var anim: ValueAnimator? = null
    private val next = Runnable { peek() }
    private var waiting = false

    fun schedule() {
        main.removeCallbacks(next)
        waiting = true
        main.postDelayed(next, random.nextLong(WAIT_MIN_MS, WAIT_MAX_MS))
    }

    fun keepUp() {
        if (!waiting && anim == null) schedule()
    }

    fun stop() {
        main.removeCallbacks(next)
        waiting = false
        anim?.cancel()
        anim = null
        onProgress(0f)
    }

    private fun peek() {
        waiting = false
        if (!canPeek()) {
            schedule()
            return
        }
        val hold = random.nextLong(HOLD_MIN_MS, HOLD_MAX_MS).toFloat()
        val total = OUT_MS + hold + BACK_MS
        anim = ValueAnimator.ofFloat(0f, total).apply {
            duration = total.toLong()
            interpolator = LinearInterpolator()
            addUpdateListener { animator ->
                val ms = animator.animatedValue as Float
                val out = when {
                    ms < OUT_MS -> EASE.getInterpolation((ms / OUT_MS).coerceIn(0f, 1f))
                    ms < OUT_MS + hold -> 1f
                    else -> 1f - EASE.getInterpolation(((ms - OUT_MS - hold) / BACK_MS).coerceIn(0f, 1f))
                }
                onProgress(out)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (anim !== animation) return
                    anim = null
                    onProgress(0f)
                    if (!cancelled && canPeek()) {
                        schedule()
                    }
                }
            })
            start()
        }
    }

    private companion object {
        const val WAIT_MIN_MS = 8_000L
        const val WAIT_MAX_MS = 20_000L
        const val HOLD_MIN_MS = 1_400L
        const val HOLD_MAX_MS = 2_600L
        const val OUT_MS = 480f
        const val BACK_MS = 560f
        val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
