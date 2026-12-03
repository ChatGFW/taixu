package top.wkbin.taixu.harness

internal val FD_DUP_PADDED = Regex("""\s+\d*>&\d+\b""")
internal val FD_DUP_PADDED_SHORT = Regex("""\s+>&\d+\b""")
internal val FD_DUP = Regex("""\d*>&\d+""")
internal val FD_DUP_SHORT = Regex(""">&\d+""")

/**
 * Shell command safety & semantic classification pipeline for [ApprovalPolicyEngine],
 * incorporating claw-code `bash_validation` / `permission_enforcer` defenses while
 * keeping [ApprovalPolicyEngine] well under `maxFileLines=400`.
 */
internal object ShellApprovalEvaluator {

    private val CD_PREFIX = Regex("""^cd\s+[^\s;&|<>\x24`()]+$""")
    private val LEADING_ENV_ASSIGNMENT = Regex("""^[a-z_][a-z0-9_]*=(?:"[^"\x24`\\]*"|'[^']*'|[^\s;&|<>\x24`()]+)\s+""")
    private val LEADING_SAFE_WRAPPER = Regex(
        """^(?:time|nice(?:\s+-n\s+-?\d+)?|timeout(?:\s+-k\s+[0-9]+[smhd]?)?\s+[0-9]+[smhd]?|env(?!\s+-))\s+""",
    )

    /**
     * Pipe filter whitelist: commands whose flags cannot execute arbitrary child commands or write files.
     * Read-only `sed` (e.g. `sed -n '1,40p'`) is allowed ONLY when [isSafeReadSed] passes.
     */
    private val SAFE_READ_FILTER = Regex("""^(head|tail|grep|wc|cat|uniq|tr|cut)(\s|$)""")

    /** Features that turn apparent readers into command executors (`awk system()`, `rg --pre`, etc.). */
    private val UNSAFE_EXEC_FEATURES = Regex("""system\s*\(|getline|popen|\|&|--pre(\s|=|$)""")

    /** `find` flags that delete/write files or execute commands. */
    private val FIND_WRITE_OR_EXEC = Regex(
        """\bfind\b.*\s(-delete|-exec|-execdir|-ok|-okdir|-fprint|-fprint0|-fprintf|-fls)\b""",
    )

    private val BLOCKED_NETWORK_OR_MUTATION = Regex(
        """\b(curl|wget|nc|ssh|scp|adb|taixu-(host|open|clipboard|notify|setting|app|screen)|mount|umount|kill|pkill|chmod|chown|rm|mv|cp|tee|apt(-get)?|apk|dnf|pacman|npm\s+(install|publish)|pip\s+install|git\s+(push|reset|clean|checkout|switch|merge|rebase|cherry-pick|commit|stash|branch\s+-[dDmM]|tag\s+-[da]))\b""",
    )

    private val GIT_SAFE_GLOBAL_FLAGS = Regex(
        """^git(?:\s+(?:--no-pager|--no-optional-locks))*\s+(status|diff|log|show|rev-parse|ls-files|ls-tree|blame|merge-base|cat-file|describe)\b""",
    )

    private val ROUTINE_PRIMARY = Regex(
        """^((?:pwd|ls|find|rg|grep|head|tail|cat|wc|uniq|tr|cut|file|stat|du|df|which|uname)(?=\s|$)|gradle(w)?\b.*(test|check|assemble)|npm\s+(test|run\s+(test|lint|build))|flutter\s+(test|analyze|build)|pytest\b|kotlinc\b|\./gradlew\b.*(test|check|assemble))""",
    )

    private val READ_ONLY_PRIMARY = Regex(
        """^(pwd|ls|find|rg|grep|head|tail|cat|wc|uniq|tr|cut|file|stat|du|df|which|uname|realpath|basename|dirname|sha256sum|md5sum)\b""",
    )

    private val SED_INPLACE_OR_SCRIPT_FILE = Regex("""(?:^|\s)-(?:[a-z]*[if]|-in-place\b|-file\b)""")
    private val SED_UNSAFE_MODIFIER = Regex(
        """(?:^|[;0-9$'\s"])(?:w|W|e)(?:\s|$)|s([^\w\s]).*?\1.*?\1[gimp0-9]*[ew]""",
    )

    private val DESTRUCTIVE_PATTERNS = listOf(
        Regex("""\brm\s+-(?:[^\s]*r[^\s]*f|[^\s]*f[^\s]*r)\b""", RegexOption.IGNORE_CASE),
        Regex("""\brm\s+-r\b""", RegexOption.IGNORE_CASE),
        Regex("""\brm\s+-rf?\s+--no-preserve-root"""),
        Regex("""\b(shred|wipefs)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bmkfs\b""", RegexOption.IGNORE_CASE),
        Regex("""\bdd\s+if=.*\bof=/dev/""", RegexOption.IGNORE_CASE),
        Regex("""\b(shutdown|reboot|halt|poweroff)\b"""),
        Regex("""\btruncate\s+-s\s+0\b""", RegexOption.IGNORE_CASE),
        Regex(""":\(\)\s*\{\s*:\|:&\s*\}"""),
        Regex(""">\s*/dev/(sd|mmcblk|nvme)""", RegexOption.IGNORE_CASE),
        Regex("""\bchmod\s+-r\s+(?:777|000)\s+/""", RegexOption.IGNORE_CASE),
    )

    private val PROTECTED_HOOK_PATHS = Regex(
        """(?:^|/)(?:\.taixu/hooks\.json|\.git/hooks(?:/|$)|\.claude/settings(?:\.local)?\.json$)""",
        RegexOption.IGNORE_CASE,
    )

    fun isProtectedHookConfigPath(rawPath: String): Boolean {
        val normalized = rawPath.trim().replace('\\', '/')
        return PROTECTED_HOOK_PATHS.containsMatchIn(normalized.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/"))
    }

    fun isRoutineCommand(command: String): Boolean =
        isSafeReadPipeline(command.trim().lowercase()) { isRoutinePrimaryCommand(it) }

    fun isReadOnlyCommand(command: String): Boolean =
        isSafeReadPipeline(command.trim().lowercase()) { isReadOnlyPrimaryCommand(it) }

    fun isDestructiveCommand(command: String): Boolean =
        DESTRUCTIVE_PATTERNS.any { it.containsMatchIn(command) }

    fun reasonForCommand(command: String): String = if (isDestructiveCommand(command)) {
        "命令匹配到删除、格式化、设备写入或关机等不可逆高危模式。"
    } else {
        "命令可能安装软件、访问外部网络、修改系统状态或影响工作区之外的资源。"
    }

    private fun isSafeReadPipeline(normalized: String, primary: (String) -> Boolean): Boolean {
        if (normalized.isBlank()) return false
        if (isDestructiveCommand(normalized)) return false
        if (hasDynamicShellSyntax(normalized)) return false
        if (listOf("\n", "\r", ";", "||", "`", "$(").any { it in normalized }) return false
        if (hasUnsafeFileRedirection(normalized)) return false

        val withoutSafeRedirects = normalized
            .replace(FD_DUP_PADDED, " ")
            .replace(FD_DUP_PADDED_SHORT, " ")
            .trim()
        if ("&" in withoutSafeRedirects.replace("&&", " ")) return false
        val pipeParts = withoutSafeRedirects.split("|").map { it.trim() }.filter { it.isNotEmpty() }
        if (pipeParts.isEmpty()) return false
        if (pipeParts.drop(1).any { !isSafeReadFilter(it) }) return false

        val leftParts = pipeParts.first().split("&&").map { it.trim() }.filter { it.isNotEmpty() }
        if (leftParts.isEmpty()) return false
        var index = 0
        if (CD_PREFIX.matches(leftParts[0])) {
            index = 1
            if (index >= leftParts.size) return false
        }
        // Invariant (from claw-code permission_enforcer): a leading read-only segment must never launder a trailing one.
        if (leftParts.size - index != 1) return false
        val coreCommand = stripSafeEnvAndWrappers(leftParts[index])
        return coreCommand.isNotEmpty() && primary(coreCommand)
    }

    internal fun stripSafeEnvAndWrappers(segment: String): String {
        var rest = segment.trimStart()
        while (rest.isNotEmpty()) {
            val envMatch = LEADING_ENV_ASSIGNMENT.find(rest)
            if (envMatch != null) {
                rest = rest.substring(envMatch.range.last + 1).trimStart()
                continue
            }
            val wrapperMatch = LEADING_SAFE_WRAPPER.find(rest)
            if (wrapperMatch != null) {
                rest = rest.substring(wrapperMatch.range.last + 1).trimStart()
                continue
            }
            break
        }
        return rest
    }

    private fun isRoutinePrimaryCommand(command: String): Boolean {
        if (hasCommonUnsafePrimitives(command)) return false
        if (isSafeReadSed(command) || GIT_SAFE_GLOBAL_FLAGS.containsMatchIn(command)) return true
        return ROUTINE_PRIMARY.containsMatchIn(command)
    }

    private fun isReadOnlyPrimaryCommand(command: String): Boolean {
        if (hasCommonUnsafePrimitives(command)) return false
        if (isSafeReadSed(command) || GIT_SAFE_GLOBAL_FLAGS.containsMatchIn(command)) return true
        return READ_ONLY_PRIMARY.containsMatchIn(command)
    }

    private fun hasCommonUnsafePrimitives(command: String): Boolean {
        val deobfuscated = shellDeobfuscated(command)
        if (deobfuscated.startsWith("git ") && "--output" in deobfuscated) return true
        if (FIND_WRITE_OR_EXEC.containsMatchIn(deobfuscated)) return true
        if (UNSAFE_EXEC_FEATURES.containsMatchIn(deobfuscated)) return true
        if (BLOCKED_NETWORK_OR_MUTATION.containsMatchIn(deobfuscated)) return true
        return false
    }

    private fun isSafeReadFilter(command: String): Boolean {
        if (hasDynamicShellSyntax(command) || "&&" in command) return false
        val stripped = stripSafeEnvAndWrappers(command)
        if (isSafeReadSed(stripped)) return true
        if (!SAFE_READ_FILTER.containsMatchIn(stripped)) return false
        return !UNSAFE_EXEC_FEATURES.containsMatchIn(shellDeobfuscated(stripped))
    }

    /**
     * Allows `sed` for read-only slicing (e.g. `sed -n '10,30p' file`) while blocking:
     * - `-i` / `--in-place` (including combined flags like `-ni`, `-Ei`)
     * - `-f` / `--file` script files
     * - GNU `sed` `w`/`W` file-write and `e` command-execution modifiers
     */
    internal fun isSafeReadSed(command: String): Boolean {
        if (!command.startsWith("sed ") && command != "sed") return false
        val deobfuscated = shellDeobfuscated(command)
        if (SED_INPLACE_OR_SCRIPT_FILE.containsMatchIn(deobfuscated)) return false
        if (UNSAFE_EXEC_FEATURES.containsMatchIn(deobfuscated)) return false
        val argsOnly = command.removePrefix("sed").trim()
        if (SED_UNSAFE_MODIFIER.containsMatchIn(argsOnly) || SED_UNSAFE_MODIFIER.containsMatchIn(deobfuscated.removePrefix("sed").trim())) {
            return false
        }
        return true
    }

    private fun shellDeobfuscated(command: String): String =
        command.replace("\"", "").replace("'", "").replace("\\", "")

    private fun hasUnsafeFileRedirection(command: String): Boolean {
        val stripped = command.replace(FD_DUP, "").replace(FD_DUP_SHORT, "")
        return ">" in stripped || "<" in stripped
    }

    private fun hasDynamicShellSyntax(command: String): Boolean {
        if (command.contains("\$(") || command.contains("`")) return true
        if (Regex("""\b(eval|source)\b""").containsMatchIn(command)) return true
        if (Regex("""\b(sh|bash|ksh|zsh|dash)\s+-c\b""").containsMatchIn(command)) return true
        return false
    }
}
