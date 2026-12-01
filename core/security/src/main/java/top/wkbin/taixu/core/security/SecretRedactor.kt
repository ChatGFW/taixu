package top.wkbin.taixu.core.security

import top.wkbin.taixu.core.common.logging.SensitiveDataRedactor

class SecretRedactor : SensitiveDataRedactor {
    override fun redact(value: String): String {
        val maskedBlocks = redactStructuredSecrets(value)
            .replace(AUTH_HEADER) { "${it.groupValues[1]} $REDACTED" }
        // Learn only within this entry so echoes of a labelled secret are also removed.
        // Do not retain credentials in a process-wide cache.
        val secrets = (SECRET_FIELDS.findAll(maskedBlocks).map { it.groupValues[3] } +
            BARE_SECRET_FIELDS.findAll(maskedBlocks).map { it.groupValues[2] })
            .filter {
                it.length >= 5 &&
                    it != REDACTED &&
                    !it.equals("Bearer", ignoreCase = true) &&
                    !it.equals("Basic", ignoreCase = true)
            }
            .distinct()
            .sortedByDescending { it.length }
            .toList()
        var result = maskedBlocks.replace(SECRET_FIELDS) { "${it.groupValues[1]}${it.groupValues[2]}$REDACTED${it.groupValues[2]}" }
        result = result.replace(BARE_SECRET_FIELDS) { match ->
            val keyPart = match.groupValues[1]
            val rawVal = match.groupValues[2]
            if (rawVal.equals("Bearer", ignoreCase = true) || rawVal.equals("Basic", ignoreCase = true)) {
                "$keyPart$rawVal"
            } else {
                "$keyPart$REDACTED"
            }
        }
        secrets.forEach { result = result.replace(it, REDACTED) }
        return result
            .replace(ENV_ASSIGNMENT, "$1=$REDACTED")
            // Structured tool arguments, including JSON and JavaScript snippets embedded in JSON.
            .replace(JSON_SECRET_VALUE, "$1$2$REDACTED$4")
            .replace(SCRIPT_SECRET_ASSIGNMENT, "$1$2$REDACTED$4")
            // Agent/browser tools frequently place account identifiers directly in expressions.
            .replace(MAINLAND_PHONE, "[PHONE_REDACTED]")
    }

    fun redact(value: String, secretValues: Collection<String>, privacyMode: Boolean = true): String {
        if (!privacyMode) return redact(value)
        var result = redact(value)
        secretValues.asSequence()
            .filter { it.length >= 5 }
            .distinct()
            .sortedByDescending { it.length }
            .forEach { secret -> result = result.replace(secret, mask(secret)) }
        return result
    }

    private fun redactStructuredSecrets(value: String): String {
        val spans = mutableListOf<Pair<IntRange, String>>()
        PEM_KEY_BLOCK.findAll(value).forEach { match ->
            spans += match.range to formatPemMask(match.value)
        }
        URL_PASSWORD.findAll(value).forEach { match ->
            match.groups[1]?.range?.let { range -> spans += range to REDACTED }
        }
        TOKEN_PATTERNS.forEach { pattern ->
            pattern.findAll(value).forEach { match -> spans += match.range to REDACTED }
        }
        OVERLAPPING_TOKEN_PATTERN.findAll(value).forEach { match ->
            match.groups[1]?.range?.let { range -> spans += range to REDACTED }
        }
        if (spans.isEmpty()) return value

        val sorted = spans.sortedBy { it.first.first }
        val merged = mutableListOf<Pair<IntRange, String>>()
        for (item in sorted) {
            val prev = merged.lastOrNull()
            if (prev != null && item.first.first <= prev.first.last) {
                val range = prev.first.first..maxOf(prev.first.last, item.first.last)
                val replacement = if (prev.second.startsWith("-----BEGIN")) prev.second else REDACTED
                merged[merged.lastIndex] = range to replacement
            } else {
                merged += item
            }
        }
        return buildString(value.length) {
            var cursor = 0
            for ((range, replacement) in merged) {
                append(value, cursor, range.first).append(replacement)
                cursor = range.last + 1
            }
            append(value, cursor, value.length)
        }
    }

    private fun formatPemMask(rawPem: String): String {
        val begin = PEM_BEGIN.find(rawPem)?.value ?: return REDACTED
        if (rawPem == begin) return begin
        if (!rawPem.contains('\n')) return REDACTED
        val end = PEM_END.find(rawPem)?.value
        return buildString {
            append(begin).append('\n').append(REDACTED)
            if (end != null) append('\n').append(end)
        }
    }

    private fun mask(secret: String): String = if (secret.length < 8) "*".repeat(secret.length)
    else secret.take(2) + "*".repeat(secret.length - 4) + secret.takeLast(2)

    private companion object {
        private const val REDACTED = "[REDACTED]"
        private const val SECRET_KEYS =
            "password|passwd|pwd|passphrase|passcode|secret|credential|api[_-]?key|apikey|access[_-]?key|private[_-]?key|access[_-]?token|refresh[_-]?token|authorization|cookie|session[_-]?token"
        private val PEM_BEGIN = Regex("""-----BEGIN [A-Z0-9 ]{0,40}PRIVATE KEY-----""")
        private val PEM_END = Regex("""-----END [A-Z0-9 ]{0,40}PRIVATE KEY-----""")
        private val PEM_KEY_BLOCK = Regex("""${PEM_BEGIN.pattern}[\s\S]*?(?:${PEM_END.pattern}|\z)""")
        private val URL_PASSWORD = Regex("""(?<![A-Za-z0-9_])[a-z][a-z0-9+.-]{1,15}://[^\s/:@?#]{0,256}:([^\s/@?#]+)@""")
        private val TOKEN_PATTERNS = listOf(
            """sk-(?:ant|proj)-[A-Za-z0-9._-]{12,}""",
            """sk-(?=[A-Za-z0-9_-]{0,255}[0-9])[A-Za-z0-9_-]{20,}""",
            """glpat-[A-Za-z0-9_-]{20,}""",
            """gh[pousr]_[A-Za-z0-9]{36,}|github_pat_[A-Za-z0-9_]{22,}""",
            """npm_[A-Za-z0-9]{36,}|hf_[A-Za-z0-9]{30,}""",
            """(?:sk|rk)_(?:live|test)_[A-Za-z0-9]{16,}|whsec_[A-Za-z0-9]{24,}""",
            """(?:AKIA|ASIA)[A-Z0-9]{16}(?![A-Za-z0-9_])|LTAI[A-Za-z0-9]{12,20}(?![A-Za-z0-9_])|AKID[A-Za-z0-9]{28,36}(?![A-Za-z0-9_])""",
            """xox[abprs]-[A-Za-z0-9-]{10,}""",
        ).map { Regex("""(?<![A-Za-z0-9_])(?:$it)""") }
        private val OVERLAPPING_TOKEN_PATTERN = Regex(
            """(?<![A-Za-z0-9_])(?=(AIza[A-Za-z0-9_-]{35}|eyJ[A-Za-z0-9_-]{8,2048}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}))""",
        )
        // Plain and JSON-escaped assignments, prefixed config fields and CLI options.
        private val SECRET_FIELDS = Regex(
            """(?i)((?<![\w-])(?:--)?(?:[a-z0-9]+[_-])*(?:$SECRET_KEYS|pass|token)(?:\\*["'])?(?:\.value)?\s*(?:[=:]\s*|\s+))(\\*["'])(.*?)(\2)""",
        )
        private val BARE_SECRET_FIELDS = Regex(
            """(?i)((?<![\w-])(?:--)?(?:[a-z0-9]+[_-])*(?:$SECRET_KEYS|pass|token)\s*[=:]\s*)([^\s,;"'\\}\[\]]+)""",
        )
        private val JSON_SECRET_VALUE = Regex(
            "(?i)([\\\"'](?:$SECRET_KEYS)[\\\"']\\s*:\\s*)([\\\"'])(.*?)(\\2)",
        )
        private val SCRIPT_SECRET_ASSIGNMENT = Regex(
            "(?i)(\\b(?:$SECRET_KEYS)(?:\\.value)?\\s*=\\s*)([\\\"'])(.*?)(\\2)",
        )
        private val MAINLAND_PHONE = Regex("(?<!\\d)1[3-9]\\d{9}(?!\\d)")
        private val ENV_ASSIGNMENT = Regex("(?i)(OPENAI_API_KEY|API_KEY|TOKEN|AUTHORIZATION)\\s*[=:]\\s*(?!(?:Bearer|Basic)\\s)[^\\s,;]+")
        private val AUTH_HEADER = Regex("(?i)(?<![A-Za-z0-9_])(Bearer|Basic)\\s+(?!\\[REDACTED\\])[A-Za-z0-9._~+/=-]+")
    }
}
