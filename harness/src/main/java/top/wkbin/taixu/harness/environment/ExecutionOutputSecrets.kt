package top.wkbin.taixu.harness.environment

import top.wkbin.taixu.runtime.LinuxEnvironmentManager
import kotlinx.coroutines.flow.first
import top.wkbin.taixu.core.datastore.AgentPreferences
import top.wkbin.taixu.core.security.SecretRedactor
import top.wkbin.taixu.harness.bot.BotSecretEnvironmentResolver

/** SSH authentication material must be masked even when environment privacy is disabled. */
internal suspend fun redactExecutionOutput(value: String, redactor: SecretRedactor,
    environments: SessionExecutionEnvironments?, legacyVariables: LinuxEnvironmentManager?, preferences: AgentPreferences?,
    sessionId: String, workspace: String, botSecrets: BotSecretEnvironmentResolver? = null): String =
    executionOutputRedactor(redactor, environments, legacyVariables, preferences, sessionId, workspace, botSecrets)(value)

/** Capture this world's privacy policy once, before a bounded search starts cropping matching lines. */
internal suspend fun executionOutputRedactor(redactor: SecretRedactor,
    environments: SessionExecutionEnvironments?, legacyVariables: LinuxEnvironmentManager?, preferences: AgentPreferences?,
    sessionId: String, workspace: String, botSecrets: BotSecretEnvironmentResolver? = null): (String) -> String {
    val secrets = executionOutputSecrets(environments, legacyVariables, sessionId, workspace)
    val botMasker = botSecrets?.createMasker() ?: { it }
    val ssh = environments?.environment(sessionId, workspace)?.id?.backend == "ssh"
    val privacy = ssh || (preferences?.environmentPrivacyMode?.first() ?: true)
    val protectedSecrets = if (ssh) secrets.filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length } else emptyList()
    return { value ->
        val maskedBotSecrets = botMasker(value)
        val protected = protectedSecrets.fold(maskedBotSecrets) { output, secret -> output.replace(secret, "[REDACTED]") }
        redactor.redact(protected, secrets, privacy)
    }
}

/** Bound worlds never consult the phone's active distribution to sanitize their output. */
internal suspend fun executionOutputSecrets(environments: SessionExecutionEnvironments?,
    legacyVariables: LinuxEnvironmentManager?, sessionId: String, workspace: String): Collection<String> {
    if (environments != null) return environments.environment(sessionId, workspace).outputSecrets()
    legacyVariables?.refreshIfNeeded()?.getOrThrow()
    return legacyVariables?.values?.value?.values.orEmpty()
}
