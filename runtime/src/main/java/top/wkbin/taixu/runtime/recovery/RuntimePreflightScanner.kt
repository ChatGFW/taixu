package top.wkbin.taixu.runtime.recovery

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale
import top.wkbin.taixu.runtime.proot.ProotGuestPathResolver
import top.wkbin.taixu.runtime.proot.ProotL2sMigrator

/**
 * SafeMode 启动前故障预检与高危全局/启动配置文件隔离器（净室移植自 dsh-Go `SafeMode.preflight` / `moveAside`）。
 *
 * - 只检查并按白名单隔离 `/root/.env`、`/opt/taixu/.env`、`/root/.bashrc`、`/root/.profile`；
 * - `.env` 命中会污染 PRoot/Shell/Node/Python/JVM 引导链的变量，`/root/.env` 豁免常规 HTTP 代理变量；
 * - 通过 [ProotGuestPathResolver] 安全读穿 rootfs 符号链接，不越出沙箱或共享存储边界；
 * - 额外探测 `.l2s` 伪硬链仓库是否为异常符号链接。
 */
object RuntimePreflightScanner {
    val MOVABLE_GUEST_PATHS = listOf(
        "/root/.env",
        "/opt/taixu/.env",
        "/root/.bashrc",
        "/root/.profile",
    )

    private val BOOTSTRAP_ENV_NAMES = setOf(
        "PATH", "HOME", "SHELL", "LD_PRELOAD", "LD_LIBRARY_PATH", "LD_AUDIT",
        "BASH_ENV", "ENV", "SHELLOPTS", "BASHOPTS", "NODE_OPTIONS", "NODE_PATH",
        "NODE_EXTRA_CA_CERTS", "PYTHONPATH", "PYTHONSTARTUP", "PYTHONHOME",
        "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS",
        "SSL_CERT_FILE", "SSL_CERT_DIR", "REQUESTS_CA_BUNDLE", "CURL_CA_BUNDLE",
        "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY",
    )
    private val BOOTSTRAP_PREFIXES = listOf("PROOT_", "TAIXU_RUNTIME_", "DYLD_", "BASH_FUNC_")
    private val PROXY_ENV_NAMES = setOf("HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY")
    private val ENV_LINE = Regex("""^\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_.-]*)\s*=""")
    private val LD_HAZARD_ASSIGN = Regex("""^\s*(?:export\s+)?(LD_PRELOAD|LD_AUDIT)\s*=\s*\S+""")
    private val PATH_ASSIGN = Regex("""^\s*(?:export\s+)?PATH\s*=\s*(.+)$""")
    private val EXIT_STMT = Regex("""^\s*exit(?:\s+[0-9]+)?\s*(?:;.*)?$""")

    data class StartupHazard(
        val guestPath: String,
        val kind: String,
        val detail: String,
        val movable: Boolean = true,
    )

    data class QuarantineResult(
        val moved: List<Pair<String, String>>,
        val failure: IOException? = null,
    )

    fun launchOnlyEnvNames(text: String, allowProxies: Boolean): List<String> =
        text.lineSequence()
            .filter { !it.trimStart().startsWith("#") }
            .mapNotNull { ENV_LINE.find(it)?.groupValues?.getOrNull(1) }
            .filter { name ->
                val upper = name.uppercase(Locale.ROOT)
                val risky = upper in BOOTSTRAP_ENV_NAMES || BOOTSTRAP_PREFIXES.any { upper.startsWith(it) }
                risky && !(allowProxies && upper in PROXY_ENV_NAMES)
            }
            .distinct()
            .toList()

    fun shellStartupHazards(text: String): List<String> {
        val hazards = linkedSetOf<String>()
        var blockDepth = 0
        for (rawLine in text.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            when {
                trimmed.startsWith("if ") || trimmed == "if" || trimmed.startsWith("case ") || trimmed.endsWith("{") ->
                    blockDepth++
                trimmed == "fi" || trimmed == "esac" || trimmed == "}" ->
                    blockDepth = (blockDepth - 1).coerceAtLeast(0)
            }
            LD_HAZARD_ASSIGN.find(trimmed)?.groupValues?.getOrNull(1)?.let { name ->
                hazards += "$name 注入会波及所有 Guest 可执行文件"
            }
            if (blockDepth == 0 && EXIT_STMT.matches(trimmed)) {
                hazards += "顶层 exit 会导致登录 Shell 启动即退出"
            }
            PATH_ASSIGN.find(trimmed)?.groupValues?.getOrNull(1)?.let { rhs ->
                val unquoted = rhs.trim().trim('"', '\'')
                val preservesSystem = unquoted.contains("\$PATH") ||
                    unquoted.contains("\${PATH}") ||
                    unquoted.contains("/usr/bin") ||
                    unquoted.contains("/bin")
                if (!preservesSystem) {
                    hazards += "PATH 覆写丢失 /usr/bin 与 \$PATH"
                }
            }
        }
        return hazards.toList()
    }

    fun scan(
        rootfsDir: File,
        homeDir: File,
        optDir: File,
    ): List<StartupHazard> {
        val layout = ProotGuestPathResolver.MountLayout(
            rootfsDir = rootfsDir,
            homeDir = homeDir,
            optDir = optDir,
        )
        val out = mutableListOf<StartupHazard>()

        readGuestText(layout, "/root/.env")?.let { text ->
            val names = launchOnlyEnvNames(text, allowProxies = true)
            if (names.isNotEmpty()) {
                out += StartupHazard(
                    guestPath = "/root/.env",
                    kind = "homeEnv",
                    detail = "设置了高风险引导环境变量 ${names.joinToString("、")}，可能阻断沙箱启动",
                    movable = true,
                )
            }
        }
        readGuestText(layout, "/opt/taixu/.env")?.let { text ->
            val names = launchOnlyEnvNames(text, allowProxies = false)
            if (names.isNotEmpty()) {
                out += StartupHazard(
                    guestPath = "/opt/taixu/.env",
                    kind = "optEnv",
                    detail = "全局工具目录 .env 设置了 ${names.joinToString("、")}，会影响所有工具运行",
                    movable = true,
                )
            }
        }
        for (rcPath in listOf("/root/.bashrc", "/root/.profile")) {
            readGuestText(layout, rcPath)?.let { text ->
                val issues = shellStartupHazards(text)
                if (issues.isNotEmpty()) {
                    out += StartupHazard(
                        guestPath = rcPath,
                        kind = "shellRc",
                        detail = issues.joinToString("；"),
                        movable = true,
                    )
                }
            }
        }

        val l2sSummary = ProotL2sMigrator.inspectStore(rootfsDir)
        if (l2sSummary.isSymlinkHazard) {
            out += StartupHazard(
                guestPath = "/.l2s",
                kind = "l2sSymlink",
                detail = ".l2s 硬链接存储目录被替换成了符号链接，拒绝自动迁移以防越界删除",
                movable = false,
            )
        }
        return out
    }

    fun quarantine(
        rootfsDir: File,
        homeDir: File,
        optDir: File,
        guestPaths: List<String>,
        stamp: String,
    ): QuarantineResult {
        val moved = ArrayList<Pair<String, String>>()
        for (guestPath in guestPaths.distinct()) {
            if (guestPath !in MOVABLE_GUEST_PATHS) continue
            val hostFile = hostFileForMovablePath(rootfsDir, homeDir, optDir, guestPath) ?: continue
            if (!hostFile.isFile && !Files.isSymbolicLink(hostFile.toPath())) continue

            var target = File(hostFile.parentFile, "${hostFile.name}.taixu-off-$stamp")
            var suffix = 1
            while (target.exists() || Files.isSymbolicLink(target.toPath())) {
                target = File(hostFile.parentFile, "${hostFile.name}.taixu-off-$stamp-${suffix++}")
            }
            if (!hostFile.renameTo(target)) {
                return QuarantineResult(
                    moved = moved,
                    failure = IOException("无法隔离 $guestPath（已完成 ${moved.size} 项）"),
                )
            }
            val destGuest = guestPath.substringBeforeLast('/') + "/" + target.name
            moved += guestPath to destGuest
        }
        return QuarantineResult(moved = moved)
    }

    private fun readGuestText(layout: ProotGuestPathResolver.MountLayout, guestPath: String): String? =
        ProotGuestPathResolver.resolve(layout, guestPath)?.let { resolved ->
            runCatching { resolved.readText(Charsets.UTF_8) }.getOrNull()
        }

    private fun hostFileForMovablePath(
        rootfsDir: File,
        homeDir: File,
        optDir: File,
        guestPath: String,
    ): File? = when {
        guestPath.startsWith("/root/") -> File(homeDir, guestPath.removePrefix("/root/"))
        guestPath.startsWith("/opt/taixu/") -> File(optDir, guestPath.removePrefix("/opt/taixu/"))
        guestPath.startsWith("/") -> File(rootfsDir, guestPath.removePrefix("/"))
        else -> null
    }
}
