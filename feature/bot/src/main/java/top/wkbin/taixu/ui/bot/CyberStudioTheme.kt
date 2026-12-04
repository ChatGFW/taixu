package top.wkbin.taixu.ui.bot

import androidx.compose.ui.graphics.Color

/** 赛博指挥舱氛围主题：默认高亮通透的「极光白昼」，支持切换「深空蓝夜」「星云紫夜」。 */
internal enum class CyberStudioAtmosphere(val label: String, val isLight: Boolean) {
    AURORA_DAY("极光白昼", true),
    CYBER_NEON("深空蓝夜", false),
    NEBULA_NIGHT("星云紫夜", false),
    ;

    fun next(): CyberStudioAtmosphere = entries[(ordinal + 1) % entries.size]
}

internal data class CyberStudioPalette(
    val isLight: Boolean,
    val backdropTop: Color,
    val backdropBottom: Color,
    val gridLine: Color,
    val deckFill: Color,
    val deckBorder: Color,
    val deckHighlight: Color,
    val accentPrimary: Color,
    val accentSecondary: Color,
    val accentWarm: Color,
    val accentSuccess: Color,
    val furnitureBody: Color,
    val furnitureRim: Color,
    val screenBg: Color,
    val skyTop: Color,
    val skyBottom: Color,
    val cityFar: Color,
    val cityNear: Color,
    val hudSurface: Color,
    val hudText: Color,
    val hudSubtext: Color,
)

internal fun cyberStudioPalette(atmosphere: CyberStudioAtmosphere): CyberStudioPalette = when (atmosphere) {
    CyberStudioAtmosphere.AURORA_DAY -> CyberStudioPalette(
        isLight = true,
        backdropTop = Color(0xFFEAF2FC),
        backdropBottom = Color(0xFFD8E6F8),
        gridLine = Color(0x243B82F6),
        deckFill = Color(0xE8F8FBFF),
        deckBorder = Color(0x8838BDF8),
        deckHighlight = Color(0xFF0284C7),
        accentPrimary = Color(0xFF0284C7),
        accentSecondary = Color(0xFF6366F1),
        accentWarm = Color(0xFFD97706),
        accentSuccess = Color(0xFF059669),
        furnitureBody = Color(0xFFDCE7F7),
        furnitureRim = Color(0xFF7FA3D1),
        screenBg = Color(0xFF172B4D),
        skyTop = Color(0xFF93C5FD),
        skyBottom = Color(0xFFE0F2FE),
        cityFar = Color(0xFF7DA9DB),
        cityNear = Color(0xFF4F82BC),
        hudSurface = Color(0xEBF8FBFF),
        hudText = Color(0xFF0F172A),
        hudSubtext = Color(0xFF475569),
    )

    CyberStudioAtmosphere.CYBER_NEON -> CyberStudioPalette(
        isLight = false,
        backdropTop = Color(0xFF1A2639),
        backdropBottom = Color(0xFF24344D),
        gridLine = Color(0x2838BDF8),
        deckFill = Color(0xDC2A3B57),
        deckBorder = Color(0x8838BDF8),
        deckHighlight = Color(0xFF38BDF8),
        accentPrimary = Color(0xFF38BDF8),
        accentSecondary = Color(0xFFA78BFA),
        accentWarm = Color(0xFFFBBF24),
        accentSuccess = Color(0xFF34D399),
        furnitureBody = Color(0xFF3B5073),
        furnitureRim = Color(0xFF6B8BB8),
        screenBg = Color(0xFF111C2D),
        skyTop = Color(0xFF1A3152),
        skyBottom = Color(0xFF305382),
        cityFar = Color(0xFF2B4973),
        cityNear = Color(0xFF1E3657),
        hudSurface = Color(0xE61E293B),
        hudText = Color(0xFFF1F5F9),
        hudSubtext = Color(0xFF94A3B8),
    )

    CyberStudioAtmosphere.NEBULA_NIGHT -> CyberStudioPalette(
        isLight = false,
        backdropTop = Color(0xFF231B3D),
        backdropBottom = Color(0xFF312554),
        gridLine = Color(0x28E879F9),
        deckFill = Color(0xDC382B61),
        deckBorder = Color(0x88F472B6),
        deckHighlight = Color(0xFFF472B6),
        accentPrimary = Color(0xFFF472B6),
        accentSecondary = Color(0xFF38BDF8),
        accentWarm = Color(0xFFFBBF24),
        accentSuccess = Color(0xFF34D399),
        furnitureBody = Color(0xFF4B3A80),
        furnitureRim = Color(0xFF836DC4),
        screenBg = Color(0xFF1B1333),
        skyTop = Color(0xFF2B1C54),
        skyBottom = Color(0xFF4B2D83),
        cityFar = Color(0xFF3F2670),
        cityNear = Color(0xFF2D1A52),
        hudSurface = Color(0xE6281E47),
        hudText = Color(0xFFF8FAFC),
        hudSubtext = Color(0xFFC4B5FD),
    )
}
