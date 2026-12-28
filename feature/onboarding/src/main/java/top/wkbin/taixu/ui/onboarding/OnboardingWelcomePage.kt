package top.wkbin.taixu.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import top.wkbin.taixu.ui.miuix.HorizontalDivider
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.wkbin.taixu.feature.onboarding.R
import top.wkbin.taixu.ui.components.RuntimeCard
import top.wkbin.taixu.ui.components.RuntimeIcon
import top.wkbin.taixu.ui.components.RuntimeIconName
import top.wkbin.taixu.ui.components.rememberRuntimeCompactHeight
@Composable
internal fun OnboardingWelcomePage(modifier: Modifier = Modifier) {
    val compactHeight = rememberRuntimeCompactHeight()
    Box(modifier.verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = if (compactHeight) 8.dp else 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compactHeight) 14.dp else 24.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 12.dp)) {
                Text(stringResource(R.string.onboarding_welcome), style = RuntimeTheme.typography.headlineLarge,
                    color = RuntimeTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
                Text(stringResource(R.string.onboarding_welcome_description), style = RuntimeTheme.typography.bodyLarge,
                    color = RuntimeTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            }
            RuntimeCard(Modifier.fillMaxWidth(), contentPadding = PaddingValues(0.dp)) {
                WelcomeFeature(RuntimeIconName.Terminal, stringResource(R.string.onboarding_feature_linux),
                    stringResource(R.string.onboarding_feature_linux_description))
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = RuntimeTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                WelcomeFeature(RuntimeIconName.Sparkles, stringResource(R.string.onboarding_feature_agent),
                    stringResource(R.string.onboarding_feature_agent_description))
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = RuntimeTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                WelcomeFeature(RuntimeIconName.Folder, stringResource(R.string.onboarding_feature_workspace),
                    stringResource(R.string.onboarding_feature_workspace_description))
            }
        }
    }
}

@Composable
private fun WelcomeFeature(icon: RuntimeIconName, title: String, description: String) {
    BasicComponent(
        startAction = {
            Box(
                modifier = Modifier
                    .padding(end = 14.dp)
                    .size(38.dp)
                    .squircleBackground(RuntimeTheme.colorScheme.primary.copy(alpha = 0.10f), 11.dp),
                contentAlignment = Alignment.Center,
            ) {
                RuntimeIcon(icon, Modifier.size(20.dp), tint = RuntimeTheme.colorScheme.primary)
            }
        },
    ) {
        Text(
            title,
            fontSize = MiuixTheme.textStyles.headline1.fontSize,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            description,
            fontSize = MiuixTheme.textStyles.body2.fontSize,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun OnboardingPageHeading(
    title: String,
    description: String,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = RuntimeTheme.typography.headlineLarge)
        Text(description, style = RuntimeTheme.typography.bodyLarge, color = RuntimeTheme.colorScheme.onSurfaceVariant)
    }
}
