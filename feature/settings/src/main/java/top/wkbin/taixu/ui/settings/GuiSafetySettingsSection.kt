package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.runtime.gui.GuiSafetyMode
import top.wkbin.taixu.runtime.gui.GuiSafetyUnlocks
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.RuntimeRadioPreference
import top.wkbin.taixu.ui.components.RuntimeSectionTitle
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.settings.LocalizedText as Text

@Composable
internal fun GuiSafetySettingsSection(
    mode: GuiSafetyMode,
    unlocks: GuiSafetyUnlocks,
    onSelectMode: (GuiSafetyMode) -> Unit,
    onUpdateUnlocks: (GuiSafetyUnlocks) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RuntimeSectionTitle("GUI 原生安全围栏")
        RuntimeCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
            RuntimeRadioPreference(
                title = "每次确认（ASK）",
                summary = "所有涉及支付、转账、删除、授权等敏感按钮每次都要确认",
                selected = mode == GuiSafetyMode.ASK,
                onClick = { onSelectMode(GuiSafetyMode.ASK) },
            )
            RuntimeRadioPreference(
                title = "按轮次放行（TASK · 推荐）",
                summary = "同一任务确认一次后放行普通操作，任务结束自动复位",
                selected = mode == GuiSafetyMode.TASK,
                onClick = { onSelectMode(GuiSafetyMode.TASK) },
            )
            RuntimeRadioPreference(
                title = "自动放行（ALWAYS）",
                summary = "跳过敏感确认按钮拦截；受保护系统页面与密码框硬拦截依然生效",
                selected = mode == GuiSafetyMode.ALWAYS,
                onClick = { onSelectMode(GuiSafetyMode.ALWAYS) },
            )
        }
        RuntimeCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
            ToggleRow(
                icon = RuntimeIconName.Shield,
                title = "允许操作受保护系统页面",
                subtitle = "关闭时拦截系统权限弹窗、无障碍/开发者选项、安装包与安全中心（默认关闭）",
                checked = unlocks.allowSystemPages,
                change = { onUpdateUnlocks(unlocks.copy(allowSystemPages = it)) },
            )
            ToggleRow(
                icon = RuntimeIconName.Shield,
                title = "允许向秘密字段自动输入",
                subtitle = "关闭时禁止向密码、支付口令、验证码框粘贴内容（默认关闭）",
                checked = unlocks.allowSecretFields,
                change = { onUpdateUnlocks(unlocks.copy(allowSecretFields = it)) },
            )
            ToggleRow(
                icon = RuntimeIconName.Terminal,
                title = "允许操作太墟自身界面",
                subtitle = "关闭时禁止宿主 GUI 工具点击太墟自身设置或对话界面（默认关闭）",
                checked = unlocks.allowOwnApp,
                change = { onUpdateUnlocks(unlocks.copy(allowOwnApp = it)) },
            )
        }
        Text(
            "安全围栏会在执行点击与粘贴前拦截 Prompt Injection 诱导，并对密码框在悬浮窗 HUD 中的回显进行 •••• 脱敏。",
            style = RuntimeTheme.typography.bodySmall,
            color = RuntimeTheme.colorScheme.onSurfaceVariant,
        )
    }
}
