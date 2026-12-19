package com.example.util

/**
 * Masks API keys, tokens, credentials, hashes, and sensitive key/value pairs before
 * any diagnostic snippet or report text is rendered, stored, or copied.
 */
object SecretRedactor {
    private val secretPatterns = listOf(
        // Google API keys (e.g., AIza...)
        Regex("""AIza[0-9A-Za-z\-_]{20,}""") to "[REDACTED_API_KEY]",
        // Generic cloud / LLM / GitHub tokens
        Regex("""\bsk-[0-9A-Za-z\-_]{16,}""") to "[REDACTED_TOKEN]",
        Regex("""\bgh[pousr]_[0-9A-Za-z]{20,}""") to "[REDACTED_GITHUB_TOKEN]",
        Regex("""\bAKIA[0-9A-Z]{16}\b""") to "[REDACTED_ACCESS_KEY]",
        Regex("""(?i)\bBearer\s+[A-Za-z0-9\-._~+/]+=*""") to "Bearer [REDACTED_TOKEN]",
        // Key-value assignments for sensitive fields
        Regex("""(?i)(api[_-]?key|secret|password|passwd|access[_-]?token|auth[_-]?token|private[_-]?key|debug[_-]?token|client[_-]?secret)\s*([=:])\s*["']?([^"'\s,;}\]]+)["']?""") to "$1$2\"[REDACTED]\"",
        // Long hex strings that resemble PBKDF2/SHA-256 hashes (48+ hex chars)
        Regex("""\b[0-9a-fA-F]{48,}\b""") to "[REDACTED_HASH]"
    )

    private val emailRegex = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}""")

    data class SecretMatch(
        val label: String,
        val lineNumber: Int
    )

    fun redact(input: String, redactEmails: Boolean = false): String {
        if (input.isBlank()) return input
        var output = input
        for ((regex, replacement) in secretPatterns) {
            output = regex.replace(output, replacement)
        }
        if (redactEmails) {
            output = emailRegex.replace(output, "[REDACTED_EMAIL]")
        }
        return output
    }

    /**
     * Detects potential literal secrets in source text without ever returning the matched secret value.
     */
    fun detectPotentialSecrets(sourceText: String): List<SecretMatch> {
        if (sourceText.isBlank()) return emptyList()
        val findings = mutableListOf<SecretMatch>()
        val detectors = listOf(
            "Google API Key literal" to Regex("""AIza[0-9A-Za-z\-_]{20,}"""),
            "OpenAI-style secret token" to Regex("""\bsk-[0-9A-Za-z\-_]{20,}"""),
            "GitHub personal access token" to Regex("""\bgh[pousr]_[0-9A-Za-z]{20,}"""),
            "AWS access key ID" to Regex("""\bAKIA[0-9A-Z]{16}\b"""),
            "Hardcoded private key block" to Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----""")
        )
        sourceText.lineSequence().forEachIndexed { idx, line ->
            val trimmed = line.trim()
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
            for ((label, regex) in detectors) {
                if (regex.containsMatchIn(line)) {
                    findings.add(SecretMatch(label = label, lineNumber = idx + 1))
                }
            }
        }
        return findings
    }
}
