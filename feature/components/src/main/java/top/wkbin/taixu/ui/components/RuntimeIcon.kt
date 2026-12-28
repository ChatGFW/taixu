package top.wkbin.taixu.ui.components

import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.rememberSymbolPainter
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.LocalContentColor
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import top.wkbin.taixu.feature.components.R
import top.wkbin.taixu.ui.miuix.RuntimeTheme

enum class RuntimeIconName {
    Home, Workspace, Terminal, Settings, Back, ChevronRight, ChevronDown, ChevronUp, Package,
    NavDashboard, NavMessage, NavRepository, NavSettings,
    Refresh, Shield, Storage, Globe, Trash, Close, Check, Alert, Logs,
    Download, Play, Stop, More, Plus, Chat, List, Copy,
    Folder, File, Code, Edit, Save, ArrowUp, Cpu, Search, Info,
    Image, Attach, VolumeOn, VolumeOff,
    // 官方精准品牌与系统/框架 Logo
    Linux, Debian, Ubuntu, Arch, Kali, Fedora, Alpine, Void,
    Android, Flutter,
    Github, Qq,
    Bot, Palette, FontSize, Battery, Bug, Update, Extension, Hub, Mount, OpenInNew, Key, Tune,
    Brain, Sparkles, Vibrate, FolderDownload, Document, SdCard, Server, Compress,
    Prompt, Wrench, Model, Network, Community, FolderOpen, Speed, Cable, Admin, Link,
    Reverse, PowerSettingsNew, Visibility, VisibilityOff, Sponsor, Mail,
    GitBranch, GitCommit, Alarm,
    Phone, Bookmark, Checklist, StickyNote, History, Hammer, BookOpen,
    Menu, Sessions, PanelLeftClose, PanelRightOpen, WriteDocument,
    Camera, Send,
}

/**
 * Miuix HyperOS Symbols 可变字重命名预设（`150f..700f`）。
 * 仅对走 [runtimeIconSymbol] 的可变符号图标生效；资源与品牌图标保持原形态。
 */
object RuntimeIconWeights {
    val Min: Float = SymbolWeights.Min
    val Light: Float = SymbolWeights.Light
    val Normal: Float = SymbolWeights.Normal
    val Regular: Float = SymbolWeights.Regular
    val Medium: Float = SymbolWeights.Medium
    val Demibold: Float = SymbolWeights.Demibold
    val Max: Float = SymbolWeights.Max
}

/**
 * 统一图标入口：Miuix 可变符号（`miuix-icons-symbol`）走 [rememberSymbolPainter] 零分配绘制，
 * 其余图标走 res/drawable（Material Symbols Rounded + 品牌 Logo）；
 * 单色图标默认跟随内容色 tint，彩色品牌 Logo 保持原色。
 */
@Composable
fun RuntimeIcon(
    name: RuntimeIconName,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    weight: Float? = null,
) {
    runtimeIconSymbol(name)?.let { symbol ->
        Icon(
            painter = rememberSymbolPainter(symbol, weight = weight ?: symbol.defaultWeight),
            contentDescription = null,
            modifier = modifier,
            tint = if (tint == Color.Unspecified) LocalContentColor.current else tint,
        )
        return
    }
    DrawableIcon(name, runtimeIconRes(name), modifier, tint)
}

/**
 * 展开/收起指示：始终绘制同一枚 chevron，展开时旋转。
 * 直接切换 chevron_right / keyboard_arrow_down / chevron_up 等不同字形会让两种状态视觉大小不一致。
 * [vertical] 用于「向下展开」的段落（收起朝下、展开朝上翻 180°）。
 */
@Composable
fun RuntimeExpandChevron(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    vertical: Boolean = false,
    weight: Float? = null,
) {
    val targetAngle = when {
        !expanded -> 0f
        vertical -> 180f
        else -> 90f
    }
    val angleState = animateFloatAsState(
        targetValue = targetAngle,
        animationSpec = RuntimeTheme.motionScheme.fastSpatialSpec(),
        label = "ExpandChevronRotation",
    )
    RuntimeIcon(
        if (vertical) RuntimeIconName.ChevronDown else RuntimeIconName.ChevronRight,
        modifier.graphicsLayer { rotationZ = angleState.value },
        tint,
        weight,
    )
}

/** Glyph as a vector for slots that only take [ImageVector] (miuix navigation items). */
@Composable
fun runtimeIconImageVector(
    name: RuntimeIconName,
    weight: Float? = null,
): ImageVector {
    runtimeIconSymbol(name)?.let { symbol ->
        val resolvedWeight = weight ?: symbol.defaultWeight
        return remember(symbol, resolvedWeight) { symbol.toImageVector(weight = resolvedWeight) }
    }
    return ImageVector.vectorResource(runtimeIconRes(name))
}

internal fun runtimeIconRes(name: RuntimeIconName): Int = when (name) {
        RuntimeIconName.Home -> R.drawable.components_ic_home
        RuntimeIconName.Workspace -> R.drawable.components_ic_workspace
        RuntimeIconName.Terminal -> R.drawable.components_ic_terminal
        RuntimeIconName.Settings -> R.drawable.components_ic_settings
        RuntimeIconName.Back -> R.drawable.components_ic_back
        RuntimeIconName.ChevronRight -> R.drawable.components_ic_chevronright
        RuntimeIconName.ChevronDown -> R.drawable.components_ic_chevrondown
        RuntimeIconName.ChevronUp -> R.drawable.components_ic_chevronup
        RuntimeIconName.Package -> R.drawable.components_ic_package
        RuntimeIconName.NavDashboard -> R.drawable.components_ic_nav_dashboard
        RuntimeIconName.NavMessage -> R.drawable.components_ic_nav_message
        RuntimeIconName.NavRepository -> R.drawable.components_ic_nav_repository
        RuntimeIconName.NavSettings -> R.drawable.components_ic_nav_settings
        RuntimeIconName.Refresh -> R.drawable.components_ic_refresh
        RuntimeIconName.Shield -> R.drawable.components_ic_shield
        RuntimeIconName.Storage -> R.drawable.components_ic_storage
        RuntimeIconName.Globe -> R.drawable.components_ic_globe
        RuntimeIconName.Trash -> R.drawable.components_ic_trash
        RuntimeIconName.Close -> R.drawable.components_ic_close
        RuntimeIconName.Check -> R.drawable.components_ic_check
        RuntimeIconName.Alert -> R.drawable.components_ic_alert
        RuntimeIconName.Logs -> R.drawable.components_ic_logs
        RuntimeIconName.Download -> R.drawable.components_ic_download
        RuntimeIconName.Play -> R.drawable.components_ic_play
        RuntimeIconName.Stop -> R.drawable.components_ic_stop
        RuntimeIconName.More -> R.drawable.components_ic_more
        RuntimeIconName.Plus -> R.drawable.components_ic_plus
        RuntimeIconName.Chat -> R.drawable.components_ic_chat
        RuntimeIconName.List -> R.drawable.components_ic_list
        RuntimeIconName.Copy -> R.drawable.components_ic_copy
        RuntimeIconName.Folder -> R.drawable.components_ic_folder
        RuntimeIconName.File -> R.drawable.components_ic_file
        RuntimeIconName.Code -> R.drawable.components_ic_code
        RuntimeIconName.Edit -> R.drawable.components_ic_edit
        RuntimeIconName.Save -> R.drawable.components_ic_save
        RuntimeIconName.ArrowUp -> R.drawable.components_ic_arrowup
        RuntimeIconName.Send -> R.drawable.components_ic_arrowup
        RuntimeIconName.Cpu -> R.drawable.components_ic_cpu
        RuntimeIconName.Search -> R.drawable.components_ic_search
        RuntimeIconName.Info -> R.drawable.components_ic_info
        RuntimeIconName.Camera -> R.drawable.components_ic_camera
        RuntimeIconName.Image -> R.drawable.components_ic_image
        RuntimeIconName.Attach -> R.drawable.components_ic_attach
        RuntimeIconName.VolumeOn -> R.drawable.components_ic_volume_on
        RuntimeIconName.VolumeOff -> R.drawable.components_ic_volume_off
        RuntimeIconName.Linux -> R.drawable.components_ic_logo_linux
        RuntimeIconName.Debian -> R.drawable.components_ic_logo_debian
        RuntimeIconName.Ubuntu -> R.drawable.components_ic_logo_ubuntu
        RuntimeIconName.Arch -> R.drawable.components_ic_logo_arch
        RuntimeIconName.Kali -> R.drawable.components_ic_logo_kali
        RuntimeIconName.Fedora -> R.drawable.components_ic_logo_fedora
        RuntimeIconName.Alpine -> R.drawable.components_ic_logo_alpine
        RuntimeIconName.Void -> R.drawable.components_ic_logo_void
        RuntimeIconName.Android -> R.drawable.components_ic_logo_android
        RuntimeIconName.Flutter -> R.drawable.components_ic_logo_flutter
        RuntimeIconName.Github -> R.drawable.components_ic_github
        RuntimeIconName.Qq -> R.drawable.components_ic_qq
        RuntimeIconName.Bot -> R.drawable.components_ic_bot
        RuntimeIconName.Palette -> R.drawable.components_ic_palette
        RuntimeIconName.FontSize -> R.drawable.components_ic_fontsize
        RuntimeIconName.Battery -> R.drawable.components_ic_battery
        RuntimeIconName.Bug -> R.drawable.components_ic_bug
        RuntimeIconName.Update -> R.drawable.components_ic_update
        RuntimeIconName.Extension -> R.drawable.components_ic_extension
        RuntimeIconName.Hub -> R.drawable.components_ic_hub
        RuntimeIconName.Mount -> R.drawable.components_ic_mount
        RuntimeIconName.OpenInNew -> R.drawable.components_ic_openinnew
        RuntimeIconName.Key -> R.drawable.components_ic_key
        RuntimeIconName.Tune -> R.drawable.components_ic_tune
        RuntimeIconName.Brain -> R.drawable.components_ic_brain
        RuntimeIconName.Sparkles -> R.drawable.components_ic_sparkles
        RuntimeIconName.Vibrate -> R.drawable.components_ic_vibrate
        RuntimeIconName.FolderDownload -> R.drawable.components_ic_folderdownload
        RuntimeIconName.Document -> R.drawable.components_ic_document
        RuntimeIconName.SdCard -> R.drawable.components_ic_sdcard
        RuntimeIconName.Server -> R.drawable.components_ic_server
        RuntimeIconName.Compress -> R.drawable.components_ic_compress
        RuntimeIconName.Prompt -> R.drawable.components_ic_prompt
        RuntimeIconName.Wrench -> R.drawable.components_ic_wrench
        RuntimeIconName.Model -> R.drawable.components_ic_model
        RuntimeIconName.Network -> R.drawable.components_ic_network
        RuntimeIconName.Community -> R.drawable.components_ic_community
        RuntimeIconName.FolderOpen -> R.drawable.components_ic_folderopen
        RuntimeIconName.Speed -> R.drawable.components_ic_speed
        RuntimeIconName.Cable -> R.drawable.components_ic_cable
        RuntimeIconName.Admin -> R.drawable.components_ic_admin
        RuntimeIconName.Link -> R.drawable.components_ic_link
        RuntimeIconName.Reverse -> R.drawable.components_ic_reverse
        RuntimeIconName.PowerSettingsNew -> R.drawable.components_ic_powersettingsnew
        RuntimeIconName.Visibility -> R.drawable.components_ic_visibility
        RuntimeIconName.VisibilityOff -> R.drawable.components_ic_visibilityoff
        RuntimeIconName.Sponsor -> R.drawable.components_ic_sponsor
        RuntimeIconName.Mail -> R.drawable.components_ic_mail
        RuntimeIconName.GitBranch -> R.drawable.components_ic_gitbranch
        RuntimeIconName.GitCommit -> R.drawable.components_ic_gitcommit
        RuntimeIconName.Alarm -> R.drawable.components_ic_alarm
        RuntimeIconName.Phone -> R.drawable.components_ic_phone
        RuntimeIconName.Bookmark -> R.drawable.components_ic_bookmark
        RuntimeIconName.Checklist -> R.drawable.components_ic_checklist
        RuntimeIconName.StickyNote -> R.drawable.components_ic_stickynote
        RuntimeIconName.History -> R.drawable.components_ic_history
        RuntimeIconName.Hammer -> R.drawable.components_ic_hammer
        RuntimeIconName.BookOpen -> R.drawable.components_ic_bookopen
        RuntimeIconName.Menu -> R.drawable.components_ic_menu
        RuntimeIconName.Sessions -> R.drawable.components_ic_sessions
        RuntimeIconName.PanelLeftClose -> R.drawable.components_ic_panel_left_close
        RuntimeIconName.PanelRightOpen -> R.drawable.components_ic_panel_right_open
        RuntimeIconName.WriteDocument -> R.drawable.components_ic_write_document
}

@Composable
private fun DrawableIcon(name: RuntimeIconName, resId: Int, modifier: Modifier, tint: Color) {
    // 彩色品牌 Logo 保持原色；单色图标跟随内容色，可被显式 tint 覆盖
    val isColorfulBrand = name in COLORFUL_BRAND_ICONS
    val effectiveTint = when {
        isColorfulBrand && tint == Color.Unspecified -> Color.Unspecified
        tint != Color.Unspecified -> tint
        else -> LocalContentColor.current
    }
    Icon(
        painter = androidx.compose.ui.res.painterResource(resId),
        contentDescription = null,
        modifier = modifier,
        tint = effectiveTint,
    )
}

/** 多色品牌 Logo 集合：不参与 tint，展示资源原始配色 */
private val COLORFUL_BRAND_ICONS = setOf(
    RuntimeIconName.Debian,
    RuntimeIconName.Ubuntu,
    RuntimeIconName.Arch,
    RuntimeIconName.Kali,
    RuntimeIconName.Fedora,
    RuntimeIconName.Alpine,
    RuntimeIconName.Void,
    RuntimeIconName.Android,
    RuntimeIconName.Flutter,
)

/**
 * 根据发行版标识返回专有官方 Linux 发行版 Logo
 */
fun distroIconFor(distroId: String): RuntimeIconName = when (distroId.lowercase()) {
    "debian" -> RuntimeIconName.Debian
    "ubuntu" -> RuntimeIconName.Ubuntu
    "arch", "archlinux" -> RuntimeIconName.Arch
    "kali" -> RuntimeIconName.Kali
    "fedora" -> RuntimeIconName.Fedora
    "alpine" -> RuntimeIconName.Alpine
    "void" -> RuntimeIconName.Void
    else -> RuntimeIconName.Linux
}
