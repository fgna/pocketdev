package de.fgna.pocketdev.transfer

/**
 * The folder that a command listed last. Bash and fish have to read it in the same way, and anything that is not
 * certain is not recognized: then nothing is offered for download.
 */
internal data class LsCommand(
    /** As typed, relative to the working directory after the command. Null is that directory itself. */
    val folder: String?,
    /** [folder] is below the home directory. */
    val inHome: Boolean = false,
    val hidden: Boolean = false,
) {
    /** The listed folder, if the command ended in [workingDirectory] and the account is at home in [home]. */
    fun path(workingDirectory: String, home: String): String = when {
        inHome -> if (folder.isNullOrEmpty()) home else "$home/$folder"
        folder == null -> workingDirectory
        folder.startsWith("/") -> folder
        else -> "$workingDirectory/$folder"
    }

    /** [unquoted] counts the characters before the first quoted one. */
    private class Word(val text: String, val unquoted: Int) {
        val plain get() = unquoted == text.length
    }

    companion object {
        /** Neither listing other folders, nor taking a value, nor leaving out files. */
        private const val HARMLESS = "1AabcCfFgGhHiklLmnNopqQrsStuUvxX"
        private val HARMLESS_LONG = setOf(
            "--all", "--almost-all", "--author", "--classify", "--color", "--file-type", "--format", "--full-time", "--group-directories-first",
            "--human-readable", "--inode", "--no-group", "--numeric-uid-gid", "--reverse", "--si", "--size", "--sort", "--time", "--time-style",
        )
        /** Without a "=", the next word is their value and no folder. */
        private val LONG_WITH_VALUE = setOf("--format", "--sort", "--time", "--time-style")
        private const val SPECIAL = "\$`*?[]{}()<>|&!^#"

        fun parse(command: String): LsCommand? {
            val words = lastCommand(command) ?: return null
            if (words.firstOrNull()?.let { it.plain && it.text == "ls" } != true) return null
            var hidden = false
            var optionsEnded = false
            val folders = mutableListOf<Word>()
            for (word in words.drop(1)) when {
                optionsEnded || !word.text.startsWith("-") || word.text == "-" -> folders += word
                word.text == "--" -> optionsEnded = true
                word.text.startsWith("--") -> {
                    if (word.text.substringBefore("=") !in HARMLESS_LONG || word.text in LONG_WITH_VALUE) return null
                    if (word.text == "--all" || word.text == "--almost-all") hidden = true
                }
                else -> {
                    if (word.text.drop(1).any { it !in HARMLESS }) return null
                    if (word.text.any { it in "aAf" }) hidden = true
                }
            }
            val folder = folders.singleOrNull() ?: return if (folders.isEmpty()) LsCommand(null, hidden = hidden) else null
            return when {
                folder.text.isEmpty() -> null
                !folder.text.startsWith("~") || folder.unquoted == 0 -> LsCommand(folder.text, hidden = hidden)
                folder.text == "~" || (folder.text.startsWith("~/") && folder.unquoted >= 2) -> LsCommand(folder.text.drop(2), inHome = true, hidden = hidden)
                else -> null
            }
        }

        /** After one of these, the commands behind it do not run any more. */
        private val ENDS_SHELL = setOf("exit", "exec", "return", "logout")

        /**
         * The words of the last command after a line break, `;` or `&&`. Null if it is not certain where it begins or
         * that it ran: after comments, nested quotes, continued lines, here documents and commands that end the shell.
         */
        private fun lastCommand(command: String): List<Word>? {
            if ("<<" in command) return null
            var words = mutableListOf<Word>()
            var last = emptyList<Word>()
            var special = false
            var ended = false
            var lastEnds = false
            val word = StringBuilder()
            var started = false
            var quotedFrom = -1
            fun endWord() {
                if (started) words += Word(word.toString(), if (quotedFrom < 0) word.length else quotedFrom)
                word.clear(); started = false; quotedFrom = -1
            }
            fun endCommand() {
                endWord()
                if (words.isNotEmpty()) {
                    if (lastEnds) ended = true
                    lastEnds = words.any { it.text in ENDS_SHELL }
                    last = if (special) emptyList() else words
                }
                words = mutableListOf(); special = false
            }
            var at = 0
            while (at < command.length) {
                when (val c = command[at]) {
                    '\'', '"' -> {
                        val end = command.indexOf(c, at + 1)
                        if (end < 0) return null
                        val text = command.substring(at + 1, end)
                        if ('\\' in text) return null
                        if (c == '"' && ("$(" in text || '`' in text)) return null
                        if (c == '"' && text.any { it in "$!" }) special = true
                        if (quotedFrom < 0) quotedFrom = word.length
                        word.append(text); started = true
                        at = end
                    }
                    '\\' -> {
                        val next = command.getOrNull(at + 1) ?: return null
                        if (next == '\n' || next == '\r') return null
                        if (next.isLetterOrDigit()) special = true
                        if (quotedFrom < 0) quotedFrom = word.length
                        word.append(next); started = true
                        at++
                    }
                    '\n', '\r', ';' -> endCommand()
                    ' ', '\t' -> endWord()
                    '&' -> if (command.getOrNull(at + 1) == '&') { endCommand(); at++ } else { special = true; started = true }
                    else -> {
                        if (c == '#' && !started) return null
                        if (c in SPECIAL) special = true
                        // A line that goes on in the next one.
                        if (c == '|' && command.substring(at + 1).trimStart(' ', '\t', '|', '&', '\r').startsWith("\n")) return null
                        word.append(c); started = true
                    }
                }
                at++
            }
            endCommand()
            return last.takeUnless { ended }
        }
    }
}
