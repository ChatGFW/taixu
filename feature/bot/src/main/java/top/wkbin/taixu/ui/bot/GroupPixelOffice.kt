package top.wkbin.taixu.ui.bot

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import android.content.pm.ApplicationInfo
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.core.model.bot.PixelAvatarRecipe
import top.wkbin.taixu.feature.bot.R
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Full-bleed pixel office. Characters are hit targets; speech bubbles use real type. */
@Composable
internal fun GroupPixelOffice(
    actors: List<OfficeActor>,
    recipes: Map<String, PixelAvatarRecipe>,
    bubbles: Map<String, String>,
    screens: Map<String, String> = emptyMap(),
    selectedId: String?,
    emptyHint: String?,
    onSelect: (String) -> Unit,
    objective: String? = null,
    tasks: List<OfficeBoardTask> = emptyList(),
    boardThought: String? = null,
    links: List<OfficeReportLink> = emptyList(),
    handoffs: List<OfficeWalkHandoff> = emptyList(),
    focus: OfficeFocusRequest? = null,
    onOpenBoard: () -> Unit = {},
    celebrating: Set<String> = emptySet(),
    modifier: Modifier = Modifier,
    scene: OfficeSceneSpec = OfficeSceneSpec.Default,
) {
    val motionEnabled = rememberMotionEnabled()
    val sceneActors = remember(actors) {
        actors.map { it.copy(y = PixelOfficeScene.y(it.y.toFloat()).roundToInt()) }
    }
    var atmosphere by rememberSaveable { mutableStateOf(CyberStudioAtmosphere.AURORA_DAY) }
    val palette = remember(atmosphere) { cyberStudioPalette(atmosphere) }
    var sceneNowMs by remember { mutableStateOf(0L) }
    LaunchedEffect(motionEnabled) {
        if (!motionEnabled) {
            sceneNowMs = 0L
            return@LaunchedEffect
        }
        while (true) {
            sceneNowMs = SystemClock.uptimeMillis()
            delay(120)
        }
    }
    var focusCursor by remember { mutableStateOf(0) }
    var showAchievements by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val game = rememberCyberGameController(context, sceneNowMs)
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(celebrating, sceneActors) {
        game.syncCelebratingBots(celebrating)
        celebrating.forEach { botId ->
            sceneActors.firstOrNull { it.botId == botId }?.let { actor ->
                game.celebrateTaskCompletion(sceneNowMs, actor, palette.accentSuccess)
            }
        }
    }
    val walkGraph = remember(scene) { scene.walkGraph() }
    val handoffState = remember(handoffs, sceneActors, motionEnabled, scene) {
        if (motionEnabled) officeHandoffState(handoffs, sceneActors, scene)
        else OfficeHandoffState(emptyList(), emptySet(), emptySet())
    }
    var interactionAt by remember(scene) { mutableStateOf(emptyMap<String, Long>()) }
    LaunchedEffect(interactionAt) {
        if (interactionAt.isEmpty()) return@LaunchedEffect
        delay(2_800)
        interactionAt = emptyMap()
    }
    val petLabel = stringResource(R.string.fbot_pixel_office_pet_cat)
    val brewLabel = stringResource(R.string.fbot_pixel_office_brew_coffee)
    val idleAnimation = if (motionEnabled) rememberOfficeIdleAnimation() else null
    val frame = idleAnimation?.frame ?: 0
    val yawnSlot = idleAnimation?.yawnSlot ?: 0
    val panXState = rememberOfficeCameraFloat(0f)
    val panYState = rememberOfficeCameraFloat(0f)
    val zoomState = rememberOfficeCameraFloat(1f)
    val metrics = remember { OfficeMetrics() }
    metrics.panX = panXState
    metrics.panY = panYState
    metrics.zoom = zoomState
    var aimed by rememberSaveable { mutableStateOf(false) }
    val debugNavigation = remember(context) {
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }
    var navigationVisible by rememberSaveable { mutableStateOf(false) }
    val toggleNavigation: (() -> Unit)? = if (debugNavigation) {
        { navigationVisible = !navigationVisible }
    } else {
        null
    }
    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .testTag("pixel-office-scene"),
    ) {
        val widthPx = constraints.maxWidth
        val heightPx = constraints.maxHeight
        val baseScale = if (widthPx > 0 && heightPx > 0) maxOf(
            widthPx / PixelOfficeRoom.WIDTH.toFloat(),
            heightPx / PixelOfficeScene.HEIGHT.toFloat(),
        ) else 1f
        metrics.updateViewport(widthPx, heightPx, baseScale)
        OfficeCameraFocusEffect(focus, sceneActors, metrics, widthPx, heightPx)
        if (widthPx > 0 && heightPx > 0) {
            val scale = metrics.scale
            val mapW = (PixelOfficeRoom.WIDTH * scale).roundToInt()
            val mapH = (PixelOfficeScene.HEIGHT * scale).roundToInt()
            LaunchedEffect(widthPx, heightPx) {
                zoomState.floatValue = zoomState.floatValue.coerceIn(metrics.minZoom, OFFICE_MAX_ZOOM)
                val (x, y) = if (!aimed) {
                    aimed = true
                    openingOfficeCamera(widthPx, heightPx, metrics.baseScale * zoomState.floatValue)
                } else {
                    clampOfficeCamera(panXState.floatValue, panYState.floatValue, metrics.baseScale * zoomState.floatValue, widthPx, heightPx)
                }
                panXState.floatValue = x
                panYState.floatValue = y
            }
            val panX = panXState.floatValue
            val panY = panYState.floatValue
            Box(Modifier.fillMaxSize().officeGestures(metrics)) {
                Canvas(Modifier.fillMaxSize()) {
                    drawCyberStudioScene(
                        scene = scene,
                        palette = palette,
                        actors = sceneActors,
                        interactionAt = interactionAt,
                        nowMs = sceneNowMs,
                        originX = panX,
                        originY = panY,
                        scale = scale,
                        motionEnabled = motionEnabled,
                    )
                }
                OfficeAmbientLayer(
                    actors = sceneActors,
                    celebrating = if (motionEnabled) celebrating else emptySet(),
                    interactionAt = interactionAt,
                    scene = scene,
                    originX = panX.roundToInt(),
                    originY = panY.roundToInt(),
                    scale = scale,
                    motionEnabled = motionEnabled,
                    modifier = Modifier.fillMaxSize(),
                )
                OfficeZoneSigns(originX = panX, originY = panY, scale = scale, scene = scene)
                OfficeTaskBoard(
                    tasks = tasks,
                    liveNote = boardThought,
                    originX = panX,
                    originY = panY,
                    scale = scale,
                    board = scene.boards.task,
                    onOpen = onOpenBoard,
                )
                if (links.isNotEmpty()) {
                    OfficeReportLinksLayer(
                        links = links,
                        actors = sceneActors,
                        walkingTaskIds = handoffState.taskIds,
                        originX = panX.roundToInt(),
                        originY = panY.roundToInt(),
                        scale = scale,
                        motionEnabled = motionEnabled,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                sceneActors.sortedBy { it.y }.forEach { actor ->
                    if (actor.botId in handoffState.courierIds) return@forEach
                    key(actor.botId) {
                        OfficeActorSprite(
                            actor = actor,
                            recipe = recipes[actor.botId] ?: PixelAvatarRecipe.fromName(actor.botId),
                            frame = frame,
                            yawnSlot = yawnSlot,
                            originX = panX.roundToInt(),
                            originY = panY.roundToInt(),
                            scale = scale,
                            sceneWidth = widthPx,
                            sceneHeight = heightPx,
                            scene = scene,
                            walkGraph = walkGraph,
                            bubble = if (actor.pose == OfficePose.THINK && actor.waitSeconds == null) {
                                null
                            } else {
                                bubbles[actor.botId]
                            },
                            screen = screens[actor.botId],
                            selected = actor.botId == selectedId,
                            onSelect = { onSelect(actor.botId) },
                        )
                    }
                }
                if (motionEnabled && handoffState.handoffs.isNotEmpty()) {
                    OfficeHandoffLayer(
                        handoffs = handoffState.handoffs,
                        actors = sceneActors,
                        recipes = recipes,
                        originX = panX.roundToInt(),
                        originY = panY.roundToInt(),
                        scale = scale,
                        scene = scene,
                        walkGraph = walkGraph,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                scene.interactions.forEach { interaction ->
                    key(interaction.id) {
                        OfficeTapTarget(
                            x = interaction.bounds.x.toFloat(), y = interaction.bounds.y.toFloat(),
                            w = interaction.bounds.width.toFloat(), h = interaction.bounds.height.toFloat(),
                            originX = panX, originY = panY, scale = scale,
                            tag = interaction.id,
                            label = if (interaction.action == OfficeInteractionAction.PET) petLabel else brewLabel,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                val now = SystemClock.uptimeMillis()
                                interactionAt = interactionAt + (interaction.id to now)
                                val cx = interaction.bounds.x + interaction.bounds.width / 2f
                                val cy = PixelOfficeScene.y(interaction.bounds.y.toFloat())
                                if (interaction.action == OfficeInteractionAction.PET) {
                                    game.awardTap(sceneNowMs, cx, cy, 5, "♥ 呼噜 +5XP", palette.accentSecondary, catDelta = 1)
                                } else {
                                    game.awardTap(sceneNowMs, cx, cy, 10, "☕ 提神 +10XP", palette.accentWarm, unlock = CyberAchievement.FIRST_BOOST)
                                }
                            },
                        )
                    }
                }
                CyberStudioGameLayer(
                    actors = sceneActors,
                    selectedId = selectedId,
                    palette = palette,
                    popups = game.popups,
                    radarPulseAtMs = game.radarPulseAtMs,
                    celebrationBurstAtMs = game.celebrationBurstAtMs,
                    celebrationOrigin = game.celebrationOrigin,
                    nowMs = sceneNowMs,
                    originX = panX,
                    originY = panY,
                    scale = scale,
                    motionEnabled = motionEnabled,
                    onTapDrone = { dx, dy ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        game.awardTap(sceneNowMs, dx, dy, 10, "🤖 巡检 +10XP", palette.accentPrimary)
                    },
                    onTapBeacon = { bx, by ->
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        game.radarPulseAtMs = if (sceneNowMs > 0L) sceneNowMs else SystemClock.uptimeMillis()
                        game.awardTap(sceneNowMs, bx, by, 15, "📡 全频扫描 +15XP", palette.accentPrimary, unlock = CyberAchievement.SIGNAL_MASTER)
                    },
                    onTapBlimp = { bx, by ->
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        game.awardTap(sceneNowMs, bx, by, 20, "🛸 捕获飞艇 +20XP", palette.accentSecondary, unlock = CyberAchievement.SKY_HUNTER)
                    },
                    onTapArcade = { ax, ay ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        interactionAt = interactionAt + ("cyber-arcade-egg" to SystemClock.uptimeMillis())
                        game.awardTap(sceneNowMs, ax, ay, 15, game.nextArcadeQuote(), palette.accentWarm)
                    },
                )
                OfficeObjectiveBoard(objective, panX, panY, scale, scene.boards.objective, isLight = palette.isLight)
                if (navigationVisible) {
                    OfficeNavigationOverlay(
                        scene = scene,
                        graph = walkGraph,
                        originX = panX,
                        originY = panY,
                        scale = scale,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (actors.isEmpty() && !emptyHint.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp).testTag("pixel-office-empty"),
                    shape = RuntimeTheme.shapes.large,
                    color = RuntimeTheme.colorScheme.surface,
                    shadowElevation = 6.dp,
                ) {
                    Text(
                        text = emptyHint,
                        style = RuntimeTheme.typography.bodyMedium,
                        color = RuntimeTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
        CyberStudioHud(
            actors = sceneActors,
            atmosphere = atmosphere,
            palette = palette,
            teamXp = game.progress.xp,
            level = game.progress.level,
            unlockedCount = game.progress.unlockedIds.size,
            onCycleAtmosphere = { atmosphere = atmosphere.next() },
            onFocusNextActive = {
                val active = sceneActors.filter {
                    it.waitSeconds != null || it.needsSecret ||
                        it.state == top.wkbin.taixu.core.model.bot.BotAvatarState.EXECUTING ||
                        it.state == top.wkbin.taixu.core.model.bot.BotAvatarState.THINKING ||
                        it.state == top.wkbin.taixu.core.model.bot.BotAvatarState.ACTIVE
                }.ifEmpty { sceneActors }
                if (active.isNotEmpty()) {
                    val target = active[focusCursor % active.size]
                    focusCursor += 1
                    onSelect(target.botId)
                }
            },
            onBoostTeam = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                sceneActors.take(6).forEachIndexed { idx, actor ->
                    game.awardTap(
                        sceneNowMs,
                        actor.x.toFloat(),
                        actor.y.toFloat(),
                        5,
                        "⚡ 干劲满满",
                        palette.accentWarm,
                        unlock = if (idx == 0) CyberAchievement.FIRST_BOOST else null,
                    )
                }
            },
            onOpenAchievements = { showAchievements = true },
            modifier = Modifier.align(Alignment.TopStart),
        )
        game.unlockedBanner?.let { badge ->
            CyberAchievementBanner(badge, palette, Modifier.align(Alignment.TopCenter).padding(top = 64.dp))
        }
        if (showAchievements) {
            CyberAchievementsDialog(state = game.progress, onDismiss = { showAchievements = false })
        }
        OfficeCameraControls(
            metrics = metrics,
            navigationVisible = navigationVisible,
            onToggleNavigation = toggleNavigation,
            isLight = palette.isLight,
            modifier = Modifier.align(Alignment.TopEnd),
        )
    }
}
