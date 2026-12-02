package top.wkbin.taixu.ui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.wkbin.taixu.ui.theme.TaiXuTheme

/** 四个视图都能用示例数据完整组合与绘制（Canvas、FlowRow、文本测量），无设备、无扫描。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w360dp-h800dp-mdpi")
class StorageUsageRenderTest {
    @get:Rule val compose = createComposeRule()

    private fun render(mode: StorageViewMode) = compose.setContent {
        CompositionLocalProvider(LocalInspectionMode provides true) {
            TaiXuTheme(dynamicColor = false) {
                StorageUsageScreen(onBack = {}, viewModel = null,
                    previewState = StorageUsageUiState(usage = sampleStorageUsage(), viewMode = mode))
            }
        }
    }

    @Test fun overviewShowsDashboardAndCleanupSuggestions() {
        render(StorageViewMode.OVERVIEW)
        compose.onNodeWithText("太墟已管理").assertIsDisplayed()
        compose.onNode(
            hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange),
        ).performScrollToNode(hasText("释放空间建议"))
        compose.onNodeWithText("释放空间建议").assertIsDisplayed()
    }

    @Test fun treemapRendersRootLevel() {
        render(StorageViewMode.TREEMAP)
        compose.onNodeWithText("存储树图").assertIsDisplayed()
    }

    @Test fun sunburstRendersWithCenterTotal() {
        render(StorageViewMode.SUNBURST)
        compose.onNodeWithText("占用旭日图").assertIsDisplayed()
        compose.onNodeWithText("已管理").assertExists()
    }

    @Test fun insightsRenderTypeBreakdown() {
        render(StorageViewMode.INSIGHTS)
        compose.onNodeWithText("文件类型构成").assertIsDisplayed()
    }
}
