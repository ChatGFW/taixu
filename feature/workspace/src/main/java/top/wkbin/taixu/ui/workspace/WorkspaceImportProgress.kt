package top.wkbin.taixu.ui.workspace

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import top.wkbin.taixu.feature.workspace.R
import top.wkbin.taixu.ui.components.RuntimeCircularProgressIndicator
import top.wkbin.taixu.ui.components.RuntimeLinearProgressIndicator as LinearProgressIndicator
import top.wkbin.taixu.ui.miuix.RuntimeTheme
import top.wkbin.taixu.ui.miuix.Surface
import top.yukonga.miuix.kmp.basic.Text

private val gitPercentRegex = Regex("""(\d{1,3})%""")

/** Git refreshes progress with carriage returns; the last nonblank segment is current. */
internal fun workspaceImportProgress(chunk: String): WorkspaceViewModel.GithubImportProgress? {
    val latest = chunk.split('\r', '\n').lastOrNull { it.isNotBlank() }?.trim() ?: return null
    return WorkspaceViewModel.GithubImportProgress(
        text = latest,
        percent = gitPercentRegex.findAll(latest).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100),
    )
}

internal fun workspaceArchiveImportProgress(
    context: Context,
    entries: Int,
    bytes: Long,
): WorkspaceViewModel.GithubImportProgress = WorkspaceViewModel.GithubImportProgress(
    text = context.getString(R.string.workspace_archive_import_progress, entries, formatArchiveSize(bytes)),
    percent = null,
)

internal fun formatArchiveSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

@Composable
internal fun WorkspaceImportProgressCard(
    title: String,
    progress: WorkspaceViewModel.GithubImportProgress?,
) {
    Surface(
        shape = RuntimeTheme.shapes.small,
        color = RuntimeTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RuntimeCircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(
                    title,
                    style = RuntimeTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = RuntimeTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                progress?.percent?.let { percent ->
                    Text(
                        "$percent%",
                        style = RuntimeTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                        color = RuntimeTheme.colorScheme.primary,
                    )
                }
            }
            val progressPercent = progress?.percent
            LinearProgressIndicator(
                progress = progressPercent?.let { percent -> { percent / 100f } },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RuntimeTheme.shapes.tiny),
            )
            progress?.let { current ->
                Text(
                    current.text,
                    style = RuntimeTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = RuntimeTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
