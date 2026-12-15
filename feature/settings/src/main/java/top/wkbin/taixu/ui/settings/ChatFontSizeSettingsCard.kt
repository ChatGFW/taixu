package top.wkbin.taixu.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.wkbin.taixu.core.datastore.AppearancePreferences
import top.wkbin.taixu.ui.components.previewOrNull
import top.wkbin.taixu.ui.components.previewStateOf
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun ChatFontSizeSettingsCard() {
    val preferences = previewOrNull { koinInject<AppearancePreferences>() }
    val savedSp by preferences?.chatFontSizeSp?.collectAsStateWithLifecycle(initialValue = 15)
        ?: previewStateOf(15)
    var sliderSp by rememberSaveable { mutableFloatStateOf(savedSp.toFloat()) }
    LaunchedEffect(savedSp) { sliderSp = savedSp.toFloat() }
    val scope = rememberCoroutineScope()
    val currentSp = sliderSp.roundToInt().coerceIn(10, 28)

    PersonalizationSection("对话正文字号") {
        Column {
            PreferenceSurface(last = false) {
                PreferenceSlider(
                    title = "消息与输入字号",
                    valueLabel = "$currentSp sp",
                    value = sliderSp,
                    range = 10f..28f,
                    steps = 17,
                    onValueChange = { sliderSp = it.roundToInt().coerceIn(10, 28).toFloat() },
                    onFinished = { scope.launch { preferences?.setChatFontSizeSp(currentSp) } },
                )
            }
            PreferenceSurface(first = false) {
                Text(
                    text = "预览：太墟本地运行环境已就绪，长文本阅读与输入框随此处字号实时联动。",
                    style = RuntimeTheme.typography.bodyMedium.copy(
                        fontSize = currentSp.sp,
                        lineHeight = (currentSp * 1.5f).roundToInt().sp,
                    ),
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }
}
