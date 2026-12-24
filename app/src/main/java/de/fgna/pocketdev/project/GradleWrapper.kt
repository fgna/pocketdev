package de.fgna.pocketdev.project

/**
 * Some projects keep the Gradle wrapper at the top, others in a folder such as android. A plain wrapper command
 * that names the wrong place is pointed at the folder that has it; every other command stays as written.
 */
internal object GradleWrapper {
    /** Whether a Gradle command names the variant of this APK, such as assembleDebug and outputs/apk/debug/app.apk. */
    fun builds(command: String, apkPath: String): Boolean {
        val variant = apkPath.substringAfter("/outputs/apk/", "").substringBeforeLast('/', "").replace("/", "")
        return variant.isNotEmpty() && "gradle" in command && Regex("(assemble|install)[A-Za-z0-9]*").findAll(command)
            .any { it.value.endsWith(variant, ignoreCase = true) }
    }

    private const val MARKER = "POCKETDEV_GRADLEW:"
    private const val ARGUMENTS = """(?: [^;&|()<>\r\n]*)?"""
    private val atTop = Regex("""\./gradlew$ARGUMENTS""")
    private val inFolder = Regex("""\(cd ([A-Za-z0-9._/-]+) && (\./gradlew$ARGUMENTS)\)""")

    private val anyFolder = Regex("""\(cd ([A-Za-z0-9._/-]+|'[^']+') && \./gradlew$ARGUMENTS\)""")

    private val defaultActions = mapOf(
        "test" to listOf("(cd android && ./gradlew test)", "./gradlew test"),
        "build" to listOf("(cd android && ./gradlew assembleDebug)", "./gradlew assembleDebug"),
    )

    /** Only Test and Build with their usual commands may be corrected; anything else was chosen on purpose. */
    fun isDefaultAction(actionId: String, command: String): Boolean = command in defaultActions[actionId].orEmpty()

    fun isPlainCommand(command: String): Boolean = atTop.matches(command) || inFolder.matches(command)

    /** The folder in which [command] starts the wrapper, or null if that is not certain. */
    fun folderOf(command: String): String? {
        if (atTop.matches(command)) return "."
        return anyFolder.matchEntire(command)?.groupValues?.get(1)?.removeSurrounding("'")
    }

    /** Prints one marked line for each wrapper near the top of the project and never fails. */
    fun searchCommand(projectPath: String): String =
        "(cd ${ProjectCommandBuilder.shellQuote(projectPath)} && find . -maxdepth 4 -name gradlew -type f " +
            "-not -path '*/.*/*' -not -path '*/node_modules/*' | sed 's/^/$MARKER/') 2>/dev/null || true"

    /** The command for the folder found by [searchCommand], or [command] itself when it fits or nothing is certain. */
    fun locate(command: String, searchOutput: String): String {
        val folders = searchOutput.lineSequence().filter { it.startsWith("$MARKER./") }
            .map { it.trim().removePrefix("$MARKER./").removeSuffix("gradlew").removeSuffix("/") }.toList()
        val match = inFolder.matchEntire(command)
        val current = match?.groupValues?.get(1)?.removePrefix("./")?.removeSuffix("/").orEmpty()
        if (folders.isEmpty() || current in folders || !isPlainCommand(command)) return command
        fun depth(folder: String) = if (folder.isEmpty()) 0 else folder.count { it == '/' } + 1
        val nearest = folders.filter { depth(it) == folders.minOf(::depth) }
        val folder = nearest.singleOrNull() ?: nearest.firstOrNull { it == "android" } ?: return command
        val wrapper = match?.groupValues?.get(2) ?: command
        if (folder.isEmpty()) return wrapper
        val target = if (folder.matches(Regex("[A-Za-z0-9._/-]+")) && !folder.startsWith("-")) folder
            else ProjectCommandBuilder.shellQuote("./$folder")
        return "(cd $target && $wrapper)"
    }
}
