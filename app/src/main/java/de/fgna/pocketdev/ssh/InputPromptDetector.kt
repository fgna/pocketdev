package de.fgna.pocketdev.ssh

/**
 * Conservative detection of visible, unfinished line-input prompts.
 * An arbitrary silent stdin wait cannot be identified from SSH output.
 * Only short, recognizable prompts at the very end of a stream qualify.
 */
internal object InputPromptDetector {
    private val prompt = Regex(
        """(?i)^(?:(?:re-)?enter(?:\s+|$)|please\s+(?:enter|type|provide)\s+|(?:github\s+|access\s+|personal\s+access\s+)?token\b|api[ _-]?key\b|value\b|read\b|name\b|reply\b|input\b|password\b|passphrase\b|username\b|verification\s+code\b)[^\r\n]{0,96}[:?]\s?$"""
    )

    // apt prints a confirmation prompt ending in [Y/n] or [y/N], without a trailing colon.
    private val aptConfirmation = Regex(
        """(?i)^do you want to continue\?\s*\[y/n\]\s?$"""
    )

    private val secret = Regex("""(?i)password|passphrase|token|api[ _-]?key|secret|verification\s+code""")
    fun maskByDefault(prompt: String?): Boolean = prompt == null || secret.containsMatchIn(prompt)

    private val secretQuestion = Regex("""(?i)(?:password|passphrase|passcode|token|api[ _-]?key|secret|verification code|\bpin\b)[^\r\n]{0,80}[:?]\s*(?:\[WARNING: [^\]]*\]\s*)?$""")

    /**
     * Whether a terminal's cursor waits behind a question for a secret, such as "[sudo] password for me:".
     * Used only to mask local input, so a false positive is harmless and any prefix is accepted.
     */
    fun asksForSecret(line: String): Boolean = secretQuestion.containsMatchIn(line.takeLast(200))

    private val question = Regex("""(?i)(?:[?:>)\]$#]|\bpress\b.*)\s?$""")

    /**
     * Whether a terminal's cursor stands behind something that looks like a question, such as "Overwrite? [y/N] ".
     * Used only to offer the text field, so any likely question is accepted.
     */
    fun asksForLine(line: String): Boolean = question.containsMatchIn(line.takeLast(200))

    // keytool may append a warning and ask for confirmation without a line break.
    private val keytool = Regex(
        """(?i)(?:^|[\r\n]|:\s*|\]\s*)(Enter keystore password:|Re-enter new password:)[ \t]*(?:\[WARNING: Input may be visible[^\]\r\n]{0,80}\]\s*)?$"""
    )

    fun detect(output: String): String? {
        keytool.find(output.takeLast(256))?.let { return it.groupValues[1] }
        if (output.isEmpty() || output.last() == '\n' || output.last() == '\r') return null
        val tail = output.takeLast(121)
        val separator = tail.lastIndexOfAny(charArrayOf('\n', '\r'))
        if (separator < 0 && output.length > tail.length) return null
        val line = tail.substring(separator + 1)
        if (line.length > 120) return null
        return line.takeIf { prompt.matches(it) || aptConfirmation.matches(it) }?.trim()
    }
}
