package com.vsultra.app.core.runtime

data class CommandValidationResult(
    val allowed: Boolean,
    val requiresConfirmation: Boolean,
    val reason: String,
)

object CommandSafetyValidator {
    private val blockedPatterns = listOf(
        Regex("""rm\s+-[a-zA-Z]*[rf][a-zA-Z]*\s+/\s*$"""),
        Regex("""rm\s+-[a-zA-Z]*[rf][a-zA-Z]*\s+/\*"""),
        Regex("""mkfs\.[a-z0-9]+"""),
        Regex("""dd\s+if=.*of=/dev/"""),
        Regex(""":\(\)\s*\{\s*:\s*\|\s*:\s*&\s*\}\s*;\s*:"""),
        Regex(""">\s*/dev/sd[a-z]"""),
        Regex("""chmod\s+-R\s+777\s+/\s*$"""),
        Regex("""(curl|wget)\s+.*\|\s*(sh|bash)\b"""),
        Regex("""\bshutdown\b|\breboot\b"""),
    )

    private val confirmationPatterns = listOf(
        Regex("""\brm\s+"""),
        Regex("""\brmdir\b"""),
        Regex("""\bchmod\b"""),
        Regex("""\bchown\b"""),
        Regex("""\bgit\s+(reset|clean|push\s+--force)"""),
        Regex("""\bkill\b"""),
        Regex("""\bpkill\b"""),
        Regex("""\bpip\s+install\b"""),
        Regex("""\bnpm\s+install\b"""),
    )

    private val secretRedactionRegex = listOf(
        Regex("""(ghp_[A-Za-z0-9]{20,})"""),
        Regex("""(github_pat_[A-Za-z0-9_]{20,})"""),
        Regex("""(AIza[0-9A-Za-z\-_]{25,})"""),
        Regex("""(AKIA[0-9A-Z]{16})"""),
        Regex("""(sk-[A-Za-z0-9\-_]{20,})"""),
        Regex("""(Bearer\s+[A-Za-z0-9._\-]{16,})"""),
        Regex("""(-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----)"""),
        Regex("""((?i)(password|secret|token|security_code|api_key)\s*[=:]\s*['"]?)[^\s'"]+"""),
    )

    fun validate(command: String): CommandValidationResult {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) {
            return CommandValidationResult(allowed = false, requiresConfirmation = false, reason = "Empty command.")
        }
        for (pattern in blockedPatterns) {
            if (pattern.containsMatchIn(trimmed)) {
                return CommandValidationResult(
                    allowed = false,
                    requiresConfirmation = false,
                    reason = "Blocked dangerous destructive system command: matches safety rule.",
                )
            }
        }
        for (pattern in confirmationPatterns) {
            if (pattern.containsMatchIn(trimmed)) {
                return CommandValidationResult(
                    allowed = true,
                    requiresConfirmation = true,
                    reason = "Command modifies files, processes, or packages and requires confirmation.",
                )
            }
        }
        return CommandValidationResult(allowed = true, requiresConfirmation = false, reason = "Safe command.")
    }

    fun redactSecrets(input: String): String {
        var out = input
        secretRedactionRegex.forEachIndexed { index, regex ->
            out = if (index < 7) {
                regex.replace(out, "[REDACTED_TOKEN]")
            } else {
                regex.replace(out) { match -> "${match.groupValues[1]}[REDACTED]" }
            }
        }
        return out
    }
}
