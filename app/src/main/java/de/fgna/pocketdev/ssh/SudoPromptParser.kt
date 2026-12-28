package de.fgna.pocketdev.ssh

/** Strip the sudo marker without withholding an unrelated program's short input prompt. */
internal class SudoPromptParser(private val emit: (CommandEvent) -> Unit) {
    private var pending = ""
    private var nativePromptTail = ""

    fun accept(chunk: String) {
        pending += chunk
        while (true) {
            val markerIndex = pending.indexOf(MARKER)
            if (markerIndex >= 0) {
                output(pending.substring(0, markerIndex))
                nativePromptTail = ""
                emit(CommandEvent.SudoPasswordRequired)
                pending = pending.substring(markerIndex + MARKER.length)
                continue
            }
            val keep = (minOf(MARKER.length - 1, pending.length) downTo 1)
                .firstOrNull { pending.endsWith(MARKER.substring(0, it)) } ?: 0
            output(pending.dropLast(keep))
            pending = pending.takeLast(keep)
            return
        }
    }

    fun finish() {
        output(pending)
        pending = ""
    }

    private fun output(text: String) {
        if (text.isEmpty()) return
        emit(CommandEvent.Output(OutputStreamKind.STDERR, text))
        // sudo/PAM can use the native prompt instead of the requested -p marker.
        // Keep it visible, but recognize it even across SSH reads, without waiting for a newline.
        nativePromptTail = (nativePromptTail + text).takeLast(256)
        if (NATIVE_PROMPT.containsMatchIn(nativePromptTail)) {
            nativePromptTail = ""
            emit(CommandEvent.SudoPasswordRequired)
        }
    }

    companion object {
        const val MARKER = "POCKETDEV_SUDO_PASSWORD_REQUIRED"
        private val NATIVE_PROMPT = Regex("""(?:^|[\r\n])\[sudo] password for [^\r\n:]{1,128}:[ \t]?\z""", RegexOption.IGNORE_CASE)
    }
}
