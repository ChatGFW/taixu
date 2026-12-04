package top.wkbin.taixu.ui.bot

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import top.wkbin.taixu.ui.components.RuntimeAlertDialog
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeTextButton
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text

internal enum class CyberAchievement(
    val id: String,
    val badge: String,
    val title: String,
    val hint: String,
) {
    FIRST_BOOST("first_boost", "☕", "能量补给官", "冲咖啡或全员提神 1 次"),
    CAT_WHISPERER("cat_whisperer", "🐾", "首席吸猫官", "抚摸工作室猫咪 3 次"),
    SKY_HUNTER("sky_hunter", "🛸", "空域猎手", "点中天际线巡航飞艇"),
    SIGNAL_MASTER("signal_master", "📡", "全频指挥官", "点击塔顶发射全频扫描"),
    COMBO_KING("combo_king", "🔥", "超频连击王", "达成 5 次以上连续互动暴击"),
    TASK_FINISHER("task_finisher", "🎯", "任务终结者", "见证 Bot 完成协作任务 1 次"),
}

internal data class CyberStudioProgressState(
    val xp: Int = 0,
    val catPets: Int = 0,
    val unlockedIds: Set<String> = emptySet(),
) {
    val level: Int get() = (xp / 100) + 1
    val levelProgress: Int get() = xp % 100
}

internal object CyberStudioProgressStore {
    private const val PREF_NAME = "cyber_studio_progress"
    private const val KEY_XP = "xp"
    private const val KEY_CAT_PETS = "cat_pets"
    private const val KEY_UNLOCKED = "unlocked_ids"

    fun load(context: Context): CyberStudioProgressState {
        val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return CyberStudioProgressState(
            xp = prefs.getInt(KEY_XP, 0),
            catPets = prefs.getInt(KEY_CAT_PETS, 0),
            unlockedIds = prefs.getStringSet(KEY_UNLOCKED, emptySet()).orEmpty().toSet(),
        )
    }

    fun save(context: Context, state: CyberStudioProgressState) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_XP, state.xp)
            .putInt(KEY_CAT_PETS, state.catPets)
            .putStringSet(KEY_UNLOCKED, state.unlockedIds)
            .apply()
    }
}

@Composable
internal fun CyberAchievementsDialog(
    state: CyberStudioProgressState,
    onDismiss: () -> Unit,
) {
    RuntimeAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("指挥舱勋章 · Lv.${state.level}（${state.xp} XP）")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "距离下一级还差 ${100 - state.levelProgress} XP · 已解锁 ${state.unlockedIds.size}/${CyberAchievement.entries.size}",
                    style = RuntimeTheme.typography.labelSmall,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(RuntimeTheme.colorScheme.surfaceVariant),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth((state.levelProgress / 100f).coerceIn(0.04f, 1f))
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(RuntimeTheme.colorScheme.primary),
                    )
                }
                CyberAchievement.entries.forEach { item ->
                    val unlocked = item.id in state.unlockedIds
                    RuntimeCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        borderColor = if (unlocked) RuntimeTheme.colorScheme.primary.copy(alpha = 0.5f)
                        else RuntimeTheme.colorScheme.outlineVariant,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(if (unlocked) item.badge else "🔒", style = RuntimeTheme.typography.titleMedium)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = item.title,
                                    style = RuntimeTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = item.hint,
                                    style = RuntimeTheme.typography.labelSmall,
                                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = if (unlocked) "已解锁" else "未解锁",
                                style = RuntimeTheme.typography.labelSmall,
                                color = if (unlocked) RuntimeTheme.colorScheme.primary
                                else RuntimeTheme.colorScheme.outline,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            RuntimeTextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

internal class CyberStudioGameController(private val context: Context) {
    var progress by mutableStateOf(CyberStudioProgressStore.load(context))
    var popups by mutableStateOf<List<CyberGamePopup>>(emptyList())
    var unlockedBanner by mutableStateOf<CyberAchievement?>(null)
    var radarPulseAtMs by mutableStateOf(0L)
    var celebrationBurstAtMs by mutableStateOf(0L)
    var celebrationOrigin by mutableStateOf(Offset(96f, 180f))
    private val celebratedTaskBots = mutableSetOf<String>()
    private var popupSeq = 0L
    private var comboCount = 0
    private var lastComboTapMs = 0L
    private var arcadeIndex = 0

    fun awardTap(
        sceneNowMs: Long,
        roomX: Float,
        roomY: Float,
        baseXp: Int,
        label: String,
        color: Color,
        catDelta: Int = 0,
        unlock: CyberAchievement? = null,
    ) {
        val now = if (sceneNowMs > 0L) sceneNowMs else SystemClock.uptimeMillis()
        comboCount = if (now - lastComboTapMs <= 3_500L) comboCount + 1 else 1
        lastComboTapMs = now
        val bonus = if (comboCount >= 3) 2 else 1
        val nextPets = progress.catPets + catDelta
        val nextUnlocked = buildSet {
            addAll(progress.unlockedIds)
            if (unlock != null) add(unlock.id)
            if (nextPets >= 3) add(CyberAchievement.CAT_WHISPERER.id)
            if (comboCount >= 5) add(CyberAchievement.COMBO_KING.id)
        }
        val newly = (nextUnlocked - progress.unlockedIds).firstOrNull()
            ?.let { id -> CyberAchievement.entries.firstOrNull { it.id == id } }
        if (newly != null) unlockedBanner = newly
        progress = progress.copy(xp = progress.xp + baseXp * bonus, catPets = nextPets, unlockedIds = nextUnlocked)
        CyberStudioProgressStore.save(context, progress)
        val text = if (comboCount >= 3) "🔥 连击x$comboCount $label" else label
        popupSeq += 1L
        popups = (popups.filter { now - it.createdAtMs < 1500L } + CyberGamePopup(popupSeq, roomX, roomY, text, color, now)).takeLast(12)
    }

    fun celebrateTaskCompletion(sceneNowMs: Long, actor: OfficeActor, color: Color) {
        if (!celebratedTaskBots.add(actor.botId)) return
        val now = if (sceneNowMs > 0L) sceneNowMs else SystemClock.uptimeMillis()
        celebrationOrigin = Offset(actor.x.toFloat(), actor.y.toFloat() - 10f)
        celebrationBurstAtMs = now
        awardTap(
            sceneNowMs = now,
            roomX = actor.x.toFloat(),
            roomY = actor.y.toFloat(),
            baseXp = 25,
            label = "🎉 任务完成 +25XP",
            color = color,
            unlock = CyberAchievement.TASK_FINISHER,
        )
    }

    fun syncCelebratingBots(current: Set<String>) {
        celebratedTaskBots.retainAll(current)
    }

    fun nextArcadeQuote(): String = ARCADE_QUOTES[arcadeIndex++ % ARCADE_QUOTES.size]

    fun prunePopups(sceneNowMs: Long) {
        val now = if (sceneNowMs > 0L) sceneNowMs else SystemClock.uptimeMillis()
        popups = popups.filter { now - it.createdAtMs < 1500L }
    }

    private companion object {
        val ARCADE_QUOTES = listOf("🎮 破纪录 9999 分", "🐾 猫咪才是真 CTO", "🚀 算力超频 120%", "✨ 发现隐藏彩蛋!")
    }
}

@Composable
internal fun rememberCyberGameController(context: Context, sceneNowMs: Long): CyberStudioGameController {
    val controller = remember(context) { CyberStudioGameController(context) }
    LaunchedEffect(controller.unlockedBanner) {
        if (controller.unlockedBanner == null) return@LaunchedEffect
        delay(2_800)
        controller.unlockedBanner = null
    }
    LaunchedEffect(controller.popups.size) {
        if (controller.popups.isEmpty()) return@LaunchedEffect
        delay(1_600)
        controller.prunePopups(sceneNowMs)
    }
    return controller
}

@Composable
internal fun CyberAchievementBanner(
    badge: CyberAchievement,
    palette: CyberStudioPalette,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RuntimeTheme.shapes.large,
        color = palette.hudSurface,
        shadowElevation = 6.dp,
    ) {
        Text(
            text = "🏆 解锁成就：${badge.badge} ${badge.title}",
            style = RuntimeTheme.typography.labelMedium,
            color = palette.accentPrimary,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}
