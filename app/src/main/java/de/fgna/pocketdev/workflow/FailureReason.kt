package de.fgna.pocketdev.workflow

private const val MAX_LINE = 200
private val control = Regex("\u001B\\[[0-9;?]*[A-Za-z]")
private val cause = Regex("""(?i)(error|fatal|exception)\b[^:]{0,40}: *\S""")

/** What common exit codes mean, or null if only the output can tell. */
internal fun exitMeaning(exitCode: Int?): String? = when (exitCode) {
    75 -> "busy, try again later"
    124 -> "took too long"
    126 -> "not allowed to run"
    127 -> "command not found"
    137 -> "ended by the server, its memory may have been full"
    143 -> "ended from outside"
    else -> null
}

/** Why a command failed, in a line or two: the meaning of its exit code and the line of its output that names the cause. */
internal fun failureReason(exitCode: Int, output: String): String {
    val lines = output.replace(control, "").lines().map(String::trim).filter(String::isNotEmpty)
    val gradle = lines.indexOfLast { it == "* What went wrong:" }
    val line = lines.getOrNull(gradle + 1).takeIf { gradle >= 0 } ?: lines.lastOrNull(cause::containsMatchIn) ?: lines.lastOrNull()
    val said = line?.let { if (it.length > MAX_LINE) it.take(MAX_LINE) + "…" else it }
    return listOfNotNull(exitMeaning(exitCode)?.let { it.replaceFirstChar(Char::uppercase) + "." }, said).joinToString(" ")
}
