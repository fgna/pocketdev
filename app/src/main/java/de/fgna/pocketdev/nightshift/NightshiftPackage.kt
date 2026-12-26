package de.fgna.pocketdev.nightshift

import android.content.Context
import de.fgna.pocketdev.project.ProjectCommandBuilder
import java.security.MessageDigest
import org.json.JSONObject

/** The version of Nightshift that belongs to this version of PocketDev. */
internal class NightshiftPackage(private val files: Map<String, String>, private val installer: String) {
    /** The same calculation as in the installer, which refuses files that do not fit to it. */
    val version: String = sha256(files.toSortedMap().map { (name, text) -> "$name:${sha256(text)}\n" }.joinToString("")).take(12)

    val script: String = """
        command -v python3 >/dev/null 2>&1 || { echo 'Python is missing on this server. Nightshift needs Python 3.11 or newer.' >&2; exit 3; }
        exec python3 -c ${ProjectCommandBuilder.shellQuote(installer)}
    """.trimIndent()

    /** One line. The installer checks the files against the version before it uses them. */
    val content: String get() = JSONObject().put("version", version).put("files", JSONObject(files)).toString()

    companion object {
        private const val HINT = "hint: "
        @Volatile private var loaded: NightshiftPackage? = null

        fun of(context: Context): NightshiftPackage = loaded ?: context.assets.run {
            fun read(name: String) = open(name).use { it.readBytes().decodeToString() }
            val names = list("nightshift").orEmpty().filter { it.endsWith(".py") || it.endsWith(".html") }
            NightshiftPackage(names.associate { "nightshift/$it" to read("nightshift/$it") }, read("nightshift-setup/install.py"))
        }.also { loaded = it }

        /** What is still missing on the server. */
        fun hints(output: String): List<String> = output.lines().filter { it.startsWith(HINT) }.map { it.removePrefix(HINT) }

        private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
