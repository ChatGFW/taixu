package top.wkbin.taixu.ui.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import top.wkbin.taixu.ui.miuix.Badge
import top.wkbin.taixu.ui.miuix.DropdownMenu
import top.wkbin.taixu.ui.miuix.DropdownMenuItem
import top.wkbin.taixu.ui.miuix.LocalTextStyle
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.MenuDefaults
import top.wkbin.taixu.ui.miuix.MenuItemColors
import top.wkbin.taixu.ui.miuix.BottomSheetDefaults
import top.wkbin.taixu.ui.miuix.ModalBottomSheet
import top.wkbin.taixu.ui.miuix.OutlinedTextField
import top.wkbin.taixu.ui.miuix.OutlinedTextFieldDefaults
import top.wkbin.taixu.ui.miuix.SheetState
import top.yukonga.miuix.kmp.basic.Text
import top.wkbin.taixu.ui.miuix.TextFieldColors
import top.wkbin.taixu.ui.miuix.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.shape.CircleShape
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
/** 全圆角药丸形状 (Capsule Shape) */
val CapsuleShape: Shape = CircleShape


// ═══════════════════════════════════════════════════════════════════════════
// 1. RuntimeSegmentedControl（药丸分段选择器）
// ═══════════════════════════════════════════════════════════════════════════

/** 标签式分段选择器。keepGlassShape 让可用背景变化时继续使用玻璃控件的轮廓。 */
@Composable
fun RuntimeSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    keepGlassShape: Boolean = false,
) {
    if (options.isEmpty()) return
    val safeIndex = selectedIndex.coerceIn(0, options.lastIndex)
    val backdrop = LocalRuntimeChromeBackdrop.current
    if (enabled && (backdrop != null || keepGlassShape)) {
        top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow(
            tabs = options,
            selectedIndex = safeIndex,
            onSelect = onSelect,
            backdrop = backdrop ?: rememberLayerBackdrop(),
            surfaceAlpha = if (backdrop != null) 1f else 0f,
            modifier = modifier,
        )
    } else {
        top.yukonga.miuix.kmp.basic.TabRowWithContour(
            tabs = options,
            selectedTabIndex = safeIndex,
            onTabSelected = { if (enabled) onSelect(it) },
            modifier = modifier,
        )
    }
}

/** 可横向滚动的多页签胶囊行（Miuix GlassScrollableTabRow），适合 4 个及以上易挤压的页签。 */
@Composable
fun RuntimeScrollableTabRow(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    if (options.isEmpty()) return
    top.yukonga.miuix.kmp.glass.GlassScrollableTabRow(
        tabs = options,
        selectedIndex = selectedIndex.coerceIn(0, options.lastIndex),
        onSelect = onSelect,
        backdrop = LocalRuntimeChromeBackdrop.current,
        modifier = modifier,
        contentPadding = contentPadding,
    )
}

// ═══════════════════════════════════════════════════════════════════════════
// 2. RuntimeOutlinedTextField & RuntimeTextField（文本输入框）
// ═══════════════════════════════════════════════════════════════════════════

/**
 * 太墟 · 描边文本输入框，委托 Miuix TextField。
 */
@Composable
fun RuntimeOutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    prefix: (@Composable () -> Unit)? = null,
    suffix: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = RuntimeTheme.shapes.medium,
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
    labelText: String? = null,
) {
    val actualInteractionSource = interactionSource ?: remember { MutableInteractionSource() }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle,
        label = label,
        labelText = labelText,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        prefix = prefix,
        suffix = suffix,
        supportingText = supportingText,
        isError = isError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        interactionSource = actualInteractionSource,
        shape = shape,
        colors = colors,
    )
}

/**
 * 填充型文本输入框别名，与 RuntimeOutlinedTextField 共享同一实现。
 */
@Composable
fun RuntimeTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    prefix: (@Composable () -> Unit)? = null,
    suffix: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape = RuntimeTheme.shapes.medium,
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors(),
    labelText: String? = null,
) {
    RuntimeOutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle,
        label = label,
        labelText = labelText,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        prefix = prefix,
        suffix = suffix,
        supportingText = supportingText,
        isError = isError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        maxLines = maxLines,
        minLines = minLines,
        interactionSource = interactionSource,
        shape = shape,
        colors = colors,
    )
}

// ═══════════════════════════════════════════════════════════════════════════
// 3. RuntimeModalBottomSheet（模态底部抽屉）
// ═══════════════════════════════════════════════════════════════════════════

/**
 * 太墟 · 模态底部抽屉，委托 Miuix WindowBottomSheet。
 */
@Composable
fun RuntimeModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    shape: Shape = RuntimeTheme.shapes.extraLarge,
    containerColor: Color = Color.Unspecified,
    contentColor: Color = RuntimeTheme.colorScheme.onSurface,
    tonalElevation: Dp = 0.dp,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    dragHandle: (@Composable () -> Unit)? = null,
    title: String? = null,
    startAction: (@Composable () -> Unit)? = null,
    endAction: (@Composable () -> Unit)? = null,
    scrollState: androidx.compose.foundation.ScrollState? = null,
    consumeHeaderPaddingInContent: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        shape = shape,
        containerColor = containerColor,
        contentColor = contentColor,
        tonalElevation = tonalElevation,
        scrimColor = scrimColor,
        dragHandle = dragHandle ?: { BottomSheetDefaults.DragHandle() },
        title = title,
        startAction = startAction,
        endAction = endAction,
        scrollState = scrollState,
        consumeHeaderPaddingInContent = consumeHeaderPaddingInContent,
        content = content,
    )
}

// ═══════════════════════════════════════════════════════════════════════════
// 4. RuntimeDropdownMenu & RuntimeDropdownMenuItem（上下文菜单）
// ═══════════════════════════════════════════════════════════════════════════

/**
 * 太墟 · 上下文菜单，委托 Miuix WindowListPopup。
 */
@Composable
fun RuntimeDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    properties: PopupProperties = PopupProperties(focusable = true),
    shape: Shape = RuntimeTheme.shapes.large,
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        offset = offset,
        properties = properties,
        shape = shape,
        content = content,
    )
}

/** 太墟 · 上下文菜单项：沿用 miuix 弹出列表的整行按压反馈。 */
@Composable
fun RuntimeDropdownMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    colors: MenuItemColors = MenuDefaults.itemColors(),
    contentPadding: PaddingValues = MenuDefaults.DropdownMenuItemContentPadding,
    interactionSource: MutableInteractionSource? = null,
) {
    DropdownMenuItem(
        text = text,
        onClick = onClick,
        modifier = modifier,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        enabled = enabled,
        colors = colors,
        contentPadding = contentPadding,
        interactionSource = interactionSource ?: remember { MutableInteractionSource() },
    )
}

// ═══════════════════════════════════════════════════════════════════════════
// 6. RuntimeBadge（状态/计数角标）
// ═══════════════════════════════════════════════════════════════════════════

/**
 * 太墟 · 状态/计数角标，委托 Miuix Badge。
 */
@Composable
fun RuntimeBadge(
    modifier: Modifier = Modifier,
    containerColor: Color = RuntimeTheme.colorScheme.error,
    contentColor: Color = RuntimeTheme.colorScheme.onError,
    content: (@Composable RowScope.() -> Unit)? = null,
) {
    Badge(
        modifier = modifier,
        containerColor = containerColor,
        contentColor = contentColor,
        content = content,
    )
}

// ═══════════════════════════════════════════════════════════════════════════
// 7. RuntimeSheetHeader（底部抽屉标准顶栏）
// ═══════════════════════════════════════════════════════════════════════════

/**
 * 太墟 · 底部抽屉顶栏：miuix 面板布局，标题居中，两侧为圆形图标动作（关闭 / 确认）。
 * 文案参数作为无障碍描述保留。
 */
@Composable
fun RuntimeSheetHeader(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onConfirm: (() -> Unit)? = null,
    confirmText: String = "完成",
    dismissText: String = "取消",
) {
    Box(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        SheetHeaderAction(RuntimeIconName.Close, dismissText, onDismiss, Modifier.align(Alignment.CenterStart))
        Text(
            text = title,
            modifier = Modifier.padding(horizontal = 56.dp),
            style = RuntimeTheme.typography.titleLarge,
            color = RuntimeTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        if (onConfirm != null) {
            SheetHeaderAction(RuntimeIconName.Check, confirmText, onConfirm, Modifier.align(Alignment.CenterEnd), primary = true)
        }
    }
}

@Composable
private fun SheetHeaderAction(
    icon: RuntimeIconName,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier,
    primary: Boolean = false,
) {
    val colors = RuntimeTheme.colorScheme
    top.yukonga.miuix.kmp.glass.GlassIconButton(
        onClick = onClick,
        modifier = modifier.semantics { contentDescription = label },
        size = 40.dp,
        fill = if (primary) colors.primary else colors.surfaceContainerHigh,
    ) {
        RuntimeIcon(icon, Modifier.size(20.dp), if (primary) colors.onPrimary else colors.onSurface)
    }
}
