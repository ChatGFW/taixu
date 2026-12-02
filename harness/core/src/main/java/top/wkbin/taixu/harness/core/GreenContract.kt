package top.wkbin.taixu.harness.core

enum class GreenLevel {
    NONE,
    TARGETED_TESTS,
    PACKAGE_CHECK,
    WORKSPACE_BUILD,
}

enum class GreenVerificationState {
    NO_CODE_MUTATION,
    UNVERIFIED_MUTATION,
    STALE_AFTER_MUTATION,
    VERIFIED,
}

data class GreenActionFact(
    val index: Int,
    val callId: String,
    val succeeded: Boolean,
    val mutatesCode: Boolean,
    val checkLevel: GreenLevel = GreenLevel.NONE,
)

data class GreenContractSummary(
    val state: GreenVerificationState = GreenVerificationState.NO_CODE_MUTATION,
    val observedLevel: GreenLevel = GreenLevel.NONE,
    val lastMutationCallId: String? = null,
    val lastVerificationCallId: String? = null,
    val passingCheckCount: Int = 0,
    val contractSatisfied: Boolean = true,
)

/**
 * Pure verification-evidence evaluator inspired by claw-code's `GreenContract`.
 *
 * Evaluates committed tool execution facts in chronological order:
 * - Never trusts model prose; only `succeeded == true` check commands count.
 * - Detects `STALE_AFTER_MUTATION` when a check passed earlier in the turn,
 *   but files were mutated again afterwards without re-running verification.
 */
object GreenContract {

    fun evaluate(
        facts: List<GreenActionFact>,
        requiredLevel: GreenLevel = GreenLevel.TARGETED_TESTS,
    ): GreenContractSummary {
        val lastMutation = facts.lastOrNull { it.mutatesCode }
        val passingChecks = facts.filter { it.succeeded && it.checkLevel > GreenLevel.NONE }
        if (lastMutation == null) {
            val bestLevel = passingChecks.maxOfOrNull { it.checkLevel } ?: GreenLevel.NONE
            return GreenContractSummary(
                state = GreenVerificationState.NO_CODE_MUTATION,
                observedLevel = bestLevel,
                lastMutationCallId = null,
                lastVerificationCallId = passingChecks.lastOrNull()?.callId,
                passingCheckCount = passingChecks.size,
                contractSatisfied = true,
            )
        }

        val postMutationPassing = passingChecks.filter { it.index > lastMutation.index }
        if (postMutationPassing.isNotEmpty()) {
            val bestLevel = postMutationPassing.maxOf { it.checkLevel }
            return GreenContractSummary(
                state = GreenVerificationState.VERIFIED,
                observedLevel = bestLevel,
                lastMutationCallId = lastMutation.callId,
                lastVerificationCallId = postMutationPassing.last().callId,
                passingCheckCount = postMutationPassing.size,
                contractSatisfied = bestLevel >= requiredLevel,
            )
        }

        val preMutationPassing = passingChecks.filter { it.index < lastMutation.index }
        if (preMutationPassing.isNotEmpty()) {
            return GreenContractSummary(
                state = GreenVerificationState.STALE_AFTER_MUTATION,
                observedLevel = GreenLevel.NONE,
                lastMutationCallId = lastMutation.callId,
                lastVerificationCallId = preMutationPassing.last().callId,
                passingCheckCount = 0,
                contractSatisfied = false,
            )
        }

        return GreenContractSummary(
            state = GreenVerificationState.UNVERIFIED_MUTATION,
            observedLevel = GreenLevel.NONE,
            lastMutationCallId = lastMutation.callId,
            lastVerificationCallId = null,
            passingCheckCount = 0,
            contractSatisfied = false,
        )
    }

    /**
     * Classifies a shell command's verification level without executing or storing it.
     * Rejects `||` fallback chains (e.g. `pytest || true`) which mask non-zero exit codes!
     */
    fun classifyShellCommand(rawCommand: String): GreenLevel {
        val trimmed = rawCommand.trim()
        if (trimmed.isEmpty() || "||" in trimmed) return GreenLevel.NONE
        val segments = trimmed.split("&&", ";")
            .map { stripLeadingEnvAndWrappers(it.substringBefore("|").trim()) }
            .filter { it.isNotEmpty() && !CD_SEGMENT.matches(it) }
        if (segments.isEmpty()) return GreenLevel.NONE
        return segments.maxOf { classifySingleSegment(it.lowercase()) }
    }

    private fun classifySingleSegment(cmd: String): GreenLevel = when {
        WORKSPACE_BUILD_PATTERN.containsMatchIn(cmd) -> GreenLevel.WORKSPACE_BUILD
        PACKAGE_CHECK_PATTERN.containsMatchIn(cmd) -> GreenLevel.PACKAGE_CHECK
        TARGETED_TEST_PATTERN.containsMatchIn(cmd) -> GreenLevel.TARGETED_TESTS
        else -> GreenLevel.NONE
    }

    internal fun stripLeadingEnvAndWrappers(segment: String): String {
        var rest = segment.trimStart()
        while (true) {
            val envMatch = LEADING_ENV_ASSIGNMENT.find(rest)
            if (envMatch != null) {
                rest = rest.substring(envMatch.range.last + 1).trimStart()
                continue
            }
            val wrapperMatch = LEADING_TRANSPARENT_WRAPPER.find(rest)
            if (wrapperMatch != null) {
                rest = rest.substring(wrapperMatch.range.last + 1).trimStart()
                continue
            }
            break
        }
        return rest
    }

    private val CD_SEGMENT = Regex("""^cd\s+\S+$""", RegexOption.IGNORE_CASE)
    private val LEADING_ENV_ASSIGNMENT = Regex("""^[A-Za-z_][A-Za-z0-9_]*=(?:"[^"]*"|'[^']*'|[^\s;|&]+)""")
    private val LEADING_TRANSPARENT_WRAPPER = Regex("""^(?:env|nice(?:\s+-n\s+-?\d+)?|timeout(?:\s+-k\s+\S+)?\s+\d+[smhd]?|time)\s+""")

    private val WORKSPACE_BUILD_PATTERN = Regex(
        """^(?:(?:\./|\.\\)?gradlew(?:\.bat)?\b.*\b(?:assemble\w*|bundle\w*|build)\b|gradle\b.*\b(?:assemble\w*|build)\b|flutter\s+build\b|cargo\s+(?:build|test)\s+.*--workspace\b|(?:npm|pnpm|yarn|bun)\s+(?:run\s+)?build\b|mvn\b.*\b(?:package|verify|install)\b|go\s+build\s+\./\.\.\.)""",
    )
    private val PACKAGE_CHECK_PATTERN = Regex(
        """^(?:(?:\./|\.\\)?gradlew(?:\.bat)?\b.*\b(?:check|architecturecheck|lint\w*|compile\w*kotlin)\b|gradle\b.*\b(?:check|lint\w*)\b|flutter\s+analyze\b|cargo\s+(?:check|clippy)\b|(?:npm|pnpm|yarn|bun)\s+(?:run\s+)?(?:lint|typecheck|check)\b|(?:npx\s+)?tsc\b.*--noemit\b|kotlinc\b|(?:python3?\s+-m\s+)?(?:mypy|ruff\s+check|flake8)\b|sh\s+-n\b|bash\s+-n\b)""",
    )
    private val TARGETED_TEST_PATTERN = Regex(
        """^(?:(?:\./|\.\\)?gradlew(?:\.bat)?\b.*\b\w*test\w*\b|gradle\b.*\b\w*test\w*\b|flutter\s+test\b|cargo\s+test\b|(?:python3?\s+-m\s+)?(?:pytest|unittest)\b|(?:npm|pnpm|yarn|bun)\s+(?:run\s+)?test\b|(?:npx\s+)?(?:jest|vitest)\b|go\s+test\b|ctest\b)""",
    )
}
