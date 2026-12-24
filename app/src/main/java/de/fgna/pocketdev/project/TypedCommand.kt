package de.fgna.pocketdev.project

/** Repairs what phone keyboards make of "cd ..". None of the repaired spellings is a working shell command. */
object TypedCommand {
    private val parentDirectory = Regex("""^[Cc]d\s*\.\s*\.(?=[/\s;&|]|$)""")

    fun repair(command: String): String = parentDirectory.replaceFirst(command, "cd ..")
}
