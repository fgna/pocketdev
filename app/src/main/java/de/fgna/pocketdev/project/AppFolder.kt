package de.fgna.pocketdev.project

/** The folder with everything that belongs into the APK, relative to the project. */
object AppFolder {
    /** Returns an empty text if there is none. */
    fun normalize(value: String): String {
        val folder = value.trim().removePrefix("./").trimEnd('/')
        if (value.isBlank()) return ""
        require(folder.isNotEmpty() && !folder.startsWith('/') && !folder.startsWith(':') && folder.none { it.isISOControl() } && folder.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
            "The app folder must be inside the project, for example android"
        }
        return folder
    }
}
