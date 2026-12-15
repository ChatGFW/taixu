package top.wkbin.taixu.ui.settings

import java.io.File
import top.wkbin.taixu.core.model.McpServerConfig
import top.wkbin.taixu.runtime.RuntimePathManager

internal data class DiscoveredMcpConfig(
    val sourceLabel: String,
    val servers: List<McpServerConfig>,
    val rawContent: String,
)

/**
 * 免启动沙箱扫描已安装的 Codex / Claude Code 本地 MCP 配置文件，供设置页一键导入。
 */
internal object SandboxMcpConfigScanner {

    private const val MAX_CONFIG_BYTES = 512L * 1024L

    fun scanRuntime(pathManager: RuntimePathManager): List<DiscoveredMcpConfig> {
        val homes = buildList {
            pathManager.listInstalledDistroIds().forEach { add(pathManager.homeDir(it)) }
            add(pathManager.homeDir)
        }.distinctBy { it.absolutePath }
        return scanDirectories(homeDirs = homes, workspaceDir = pathManager.workspaceDir)
    }

    fun scanDirectories(
        homeDirs: List<File>,
        workspaceDir: File?,
    ): List<DiscoveredMcpConfig> {
        val candidates = linkedMapOf<String, Pair<String, File>>()
        for (home in homeDirs) {
            addCandidate(candidates, "Codex (~/.codex/config.toml)", File(home, ".codex/config.toml"))
            addCandidate(candidates, "Claude Code (~/.claude.json)", File(home, ".claude.json"))
            addCandidate(candidates, "Claude Code (~/.claude/settings.json)", File(home, ".claude/settings.json"))
        }
        if (workspaceDir != null) {
            addCandidate(candidates, "工作区 (.mcp.json)", File(workspaceDir, ".mcp.json"))
        }

        val discovered = mutableListOf<DiscoveredMcpConfig>()
        for ((_, entry) in candidates) {
            val (label, file) = entry
            val raw = readBoundedText(file) ?: continue
            val parsed = parseMcpImport(raw).getOrNull().orEmpty()
            if (parsed.isNotEmpty()) {
                discovered += DiscoveredMcpConfig(
                    sourceLabel = label,
                    servers = parsed,
                    rawContent = raw,
                )
            }
        }
        return discovered
    }

    private fun addCandidate(
        map: MutableMap<String, Pair<String, File>>,
        label: String,
        file: File,
    ) {
        if (!file.isFile) return
        val key = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        map.putIfAbsent(key, label to file)
    }

    private fun readBoundedText(file: File): String? {
        if (!file.isFile || !file.canRead()) return null
        val len = file.length()
        if (len <= 0L || len > MAX_CONFIG_BYTES) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
    }
}
