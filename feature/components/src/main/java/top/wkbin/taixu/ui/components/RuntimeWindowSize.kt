package top.wkbin.taixu.ui.components

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Window width tiers following the Material 3 breakpoints (600dp / 840dp). */
enum class RuntimeWidthClass {
    Compact, Medium, Expanded;

    /** Medium and Expanded keep a navigation rail or docked sidebar on screen. */
    val hasPersistentNavigation: Boolean get() = this != Compact

    companion object {
        const val MEDIUM_MIN_WIDTH_DP = 600f
        const val EXPANDED_MIN_WIDTH_DP = 840f
        const val COMPACT_MAX_HEIGHT_DP = 480f
    }
}

fun widthClassOf(widthDp: Float): RuntimeWidthClass = when {
    widthDp >= RuntimeWidthClass.EXPANDED_MIN_WIDTH_DP -> RuntimeWidthClass.Expanded
    widthDp >= RuntimeWidthClass.MEDIUM_MIN_WIDTH_DP -> RuntimeWidthClass.Medium
    else -> RuntimeWidthClass.Compact
}

fun isCompactHeightDp(heightDp: Float): Boolean =
    heightDp > 0f && heightDp < RuntimeWidthClass.COMPACT_MAX_HEIGHT_DP

val LocalRuntimeWidthClass = compositionLocalOf { RuntimeWidthClass.Compact }

@Composable
private fun rememberRuntimeWindowWidthDp(): Float {
    val density = LocalDensity.current
    val windowWidthPx = LocalWindowInfo.current.containerSize.width
    return if (windowWidthPx > 0) {
        windowWidthPx / density.density
    } else {
        val configuration = LocalConfiguration.current
        configuration.screenWidthDp * (configuration.densityDpi / 160f) / density.density
    }
}

/**
 * Measures the current window in the active [LocalDensity], so the in-app page scale also moves
 * the breakpoints. Falls back to the configuration width before the window has been measured.
 */
@Composable
fun rememberRuntimeWidthClass(): RuntimeWidthClass = widthClassOf(rememberRuntimeWindowWidthDp())

/** True when window height is below the Material 3 compact-height breakpoint (480dp, e.g. landscape phones). */
@Composable
fun rememberRuntimeCompactHeight(): Boolean {
    val density = LocalDensity.current
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val heightDp = if (windowHeightPx > 0) {
        windowHeightPx / density.density
    } else {
        val configuration = LocalConfiguration.current
        configuration.screenHeightDp * (configuration.densityDpi / 160f) / density.density
    }
    return isCompactHeightDp(heightDp)
}

@Composable
fun ProvideRuntimeWidthClass(content: @Composable () -> Unit) {
    val widthDp = rememberRuntimeWindowWidthDp()
    CompositionLocalProvider(
        LocalRuntimeWidthClass provides widthClassOf(widthDp),
        LocalRuntimePageWidth provides widthDp.dp,
        content = content,
    )
}

/** Shared motion for adaptive pane changes; matches the reveal drawer spring. */
object RuntimeAdaptiveMotion {
    fun <T> spec(): FiniteAnimationSpec<T> = spring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    val dp: FiniteAnimationSpec<Dp> = spec()
    val float: FiniteAnimationSpec<Float> = spec()
}
