package top.wkbin.taixu.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import top.wkbin.taixu.core.common.shell.ShellQuote
import top.wkbin.taixu.core.model.ExecutionMode
import top.wkbin.taixu.runtime.bridge.StateVerification
import top.wkbin.taixu.runtime.privilege.PrivilegeInfo
import top.wkbin.taixu.runtime.privilege.PrivilegeManager

/**
 * Harness 侧宿主状态写入的「写前读 + 写后回读」校验器：
 * 覆盖 `settings_put` 与 `package_disable/package_enable/app_freeze/app_unfreeze`，
 * 未能回读确认时返回 `STATE_CHANGE_UNCONFIRMED`，防止 ROM/系统权限静默吞掉写操作。
 */
internal object HostWriteVerifier {
    private val VALID_NAMESPACES = setOf("system", "secure", "global")
    private val SETTING_KEY_REGEX = Regex("^[A-Za-z0-9._-]{1,160}$")
    private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+$")
    private val VERIFIED_PACKAGE_ACTIONS = setOf(
        "package_disable",
        "package_enable",
        "app_freeze",
        "app_unfreeze",
    )

    fun isVerifiedAction(action: String): Boolean =
        action == "settings_put" || action in VERIFIED_PACKAGE_ACTIONS

    internal interface HostStateReader {
        suspend fun getPrivilegeInfo(): PrivilegeInfo
        suspend fun executeShellCommand(command: String): top.wkbin.taixu.runtime.privilege.ShellExecResult
        fun readSystemSetting(key: String): String?
    }

    private fun PrivilegeManager.asReader(): HostStateReader = object : HostStateReader {
        override suspend fun getPrivilegeInfo(): PrivilegeInfo = this@asReader.getPrivilegeInfo()
        override suspend fun executeShellCommand(command: String) = this@asReader.executeShellCommand(command)
        override fun readSystemSetting(key: String): String? = this@asReader.readSystemSetting(key)
    }

    suspend fun readBefore(
        action: String,
        args: JsonObject,
        manager: PrivilegeManager,
    ): String? = readBefore(action, args, manager.asReader())

    internal suspend fun readBefore(
        action: String,
        args: JsonObject,
        reader: HostStateReader,
    ): String? {
        if (!isVerifiedAction(action)) return null
        val info = reader.getPrivilegeInfo()
        return when (action) {
            "settings_put" -> readSetting(args, reader, info)
            in VERIFIED_PACKAGE_ACTIONS -> readPackageEnabledState(args, reader, info)
            else -> null
        }
    }

    suspend fun verifyAfter(
        action: String,
        args: JsonObject,
        manager: PrivilegeManager,
        before: String?,
        rawOutput: String,
    ): Pair<Boolean, String> = verifyAfter(action, args, manager.asReader(), before, rawOutput)

    internal suspend fun verifyAfter(
        action: String,
        args: JsonObject,
        reader: HostStateReader,
        before: String?,
        rawOutput: String,
    ): Pair<Boolean, String> {
        if (!isVerifiedAction(action)) return true to rawOutput
        val info = reader.getPrivilegeInfo()
        val report = when (action) {
            "settings_put" -> {
                val ns = validNamespace(args) ?: return true to rawOutput
                val key = validSettingKey(args) ?: return true to rawOutput
                if (!canReadSetting(ns, info)) return true to rawOutput
                val expected = JsonArgs.requireString(args, "value")
                StateVerification.pollReadback(
                    target = "settings.$ns.$key",
                    before = before,
                    expected = expected,
                ) { readSetting(args, reader, info) }
            }
            in VERIFIED_PACKAGE_ACTIONS -> {
                if (!hasPrivilegedShell(info)) return true to rawOutput
                val pkg = validPackage(args) ?: return true to rawOutput
                val expected = if (action == "package_disable" || action == "app_freeze") "disabled" else "enabled"
                StateVerification.pollReadback(
                    target = "package.$pkg.state",
                    before = before,
                    expected = expected,
                ) { readPackageEnabledState(args, reader, info) }
            }
            else -> return true to rawOutput
        }
        val combined = buildString {
            appendLine(report.formatForAgent())
            if (rawOutput.isNotBlank()) append(rawOutput.trim())
        }.trim()
        return report.verified to combined
    }

    private fun hasPrivilegedShell(info: PrivilegeInfo): Boolean =
        info.mode != ExecutionMode.PROOT && info.modeActive

    private fun canReadSetting(ns: String, info: PrivilegeInfo): Boolean =
        hasPrivilegedShell(info) || ns == "system"

    private fun validNamespace(args: JsonObject): String? =
        args["namespace"]?.jsonPrimitive?.content?.trim()?.lowercase()?.takeIf { it in VALID_NAMESPACES }

    private fun validSettingKey(args: JsonObject): String? =
        args["key"]?.jsonPrimitive?.content?.trim()?.takeIf { SETTING_KEY_REGEX.matches(it) }

    private fun validPackage(args: JsonObject): String? =
        args["package"]?.jsonPrimitive?.content?.trim()?.takeIf { PACKAGE_NAME_REGEX.matches(it) }

    private suspend fun readSetting(args: JsonObject, reader: HostStateReader, info: PrivilegeInfo): String? {
        val ns = validNamespace(args) ?: return null
        val key = validSettingKey(args) ?: return null
        if (!hasPrivilegedShell(info)) {
            return if (ns == "system") reader.readSystemSetting(key) else null
        }
        val res = reader.executeShellCommand("/system/bin/settings get ${ShellQuote.of(ns)} ${ShellQuote.of(key)}")
        return if (res.success) res.stdout else null
    }

    private suspend fun readPackageEnabledState(args: JsonObject, reader: HostStateReader, info: PrivilegeInfo): String? {
        if (!hasPrivilegedShell(info)) return null
        val pkg = validPackage(args) ?: return null
        val user = JsonArgs.optionalLong(args, "user", 0L, 0L, 999L)
        val installed = reader.executeShellCommand("/system/bin/pm list packages --user $user ${ShellQuote.of(pkg)}")
        if (!installed.success || installed.stdout.lineSequence().none { it.trim() == "package:$pkg" }) return null
        val res = reader.executeShellCommand("/system/bin/pm list packages -d --user $user ${ShellQuote.of(pkg)}")
        if (!res.success) return null
        return if (res.stdout.lineSequence().any { it.trim() == "package:$pkg" }) "disabled" else "enabled"
    }
}
