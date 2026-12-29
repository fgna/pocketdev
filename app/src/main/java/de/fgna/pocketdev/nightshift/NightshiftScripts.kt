package de.fgna.pocketdev.nightshift

import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.RepositoryEndpoint
import org.json.JSONObject

/**
 * Asks Nightshift's board from its own server, so it can stay on the loopback address. The key of the board never
 * leaves that server: it is read there and reaches curl through a pipe, not through its arguments.
 */
internal object NightshiftScripts {
    private const val ANSWER = "POCKETDEV_NIGHTSHIFT:"
    private const val STATUS = "POCKETDEV_NIGHTSHIFT_STATUS:"
    const val NOT_INSTALLED = "Nightshift is not installed on this server."
    /** What Nightshift says without a repository. */
    const val NOT_CONFIGURED = "no configuration at "
    private const val FIND = "PATH=\"@HOME/.local/bin:@PATH\"; export PATH; " +
        "command -v nightshift >/dev/null 2>&1 || { echo '$NOT_INSTALLED' >&2; exit 3; }"
    private const val WAIT_FOR_BOARD = """url="@(nightshift board --url </dev/null)" || exit 4
            for attempt in 1 2 3 4 5 6 7 8 9 10; do
              curl --noproxy '*' -s --max-time 2 -o /dev/null "@{url%%/#*}/" && exit 0
              sleep 1
            done
            exit 0"""
    private const val LOG = "POCKETDEV_NIGHTSHIFT_LOG:"

    fun load(fresh: Boolean): String = request("/api/board" + if (fresh) "?fresh" else "", null) + "\n" +
        "journalctl --user -u nightshift -n 60 --no-pager -o cat 2>/dev/null | sed 's/^/$LOG/'\nexit 0"

    fun post(path: String, body: JSONObject): String = request(path, body.toString())

    /** Adds a repository to Nightshift's configuration. */
    fun add(name: String, automerge: Boolean, test: String = "") = configure(if (automerge) "add" else "add --no-merge", name, test)

    fun remove(name: String) = configure("remove", name)

    fun automerge(name: String, on: Boolean) = configure("automerge", name, if (on) "on" else "off")

    /** The board restarts after a change of the configuration, so this waits until it answers again. */
    private fun configure(command: String, name: String, value: String = ""): String {
        require(RepositoryEndpoint.validName(name)) { "$name is no GitHub repository." }
        return """
            $FIND
            nightshift $command -- ${ProjectCommandBuilder.shellQuote(name)} %VALUE% </dev/null || exit 4
            $WAIT_FOR_BOARD
        """.trimIndent().replace("@", "$").replace("%VALUE%", if (value.isEmpty()) "" else ProjectCommandBuilder.shellQuote(value))
    }

    private fun request(path: String, body: String?): String {
        // Quoted for the configuration format of curl, then for the shell.
        val data = body?.let { "data-raw = \"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" }
        return """
            $FIND
            command -v curl >/dev/null 2>&1 || { echo 'curl is missing on this server.' >&2; exit 3; }
            url="@(nightshift board --url </dev/null)" || exit 4
            answer="@(printf 'header = "X-Nightshift-Key: %s"\n%s\n' "@{url#*#}" %DATA% |
              curl --config - --noproxy '*' -sS --max-time 100 -w '\n$STATUS%{http_code}' "@{url%%/#*}$path")" ||
              { echo 'The Nightshift board does not answer. Run on the server: systemctl --user restart nightshift-board' >&2; exit 5; }
            printf '$ANSWER%s\n' "@answer"
        """.trimIndent().replace("@", "$").replace("%DATA%", ProjectCommandBuilder.shellQuote(data.orEmpty()))
    }

    /** The answer of the board, or an exception with the reason it gave. */
    fun parse(output: String): JSONObject {
        val lines = output.lines()
        val answer = lines.firstOrNull { it.startsWith(ANSWER) }?.removePrefix(ANSWER)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        val status = lines.firstOrNull { it.startsWith(STATUS) }?.removePrefix(STATUS)?.trim()
        check(answer != null && (status == "200" || answer.has("error"))) { "The answer of Nightshift was not understood. Update Nightshift on the server." }
        check(status == "200") { answer.getString("error") }
        return answer
    }

    /** What Nightshift wrote. Of the lines of systemd only those stay that say why a run ended badly. */
    fun log(output: String): String = output.lineSequence().filter { it.startsWith(LOG) }.map { it.removePrefix(LOG) }
        .filterNot { SYSTEMD.containsMatchIn(it) && !BAD_END.containsMatchIn(it) }.joinToString("\n")

    private val SYSTEMD = Regex("^(nightshift\\.service: |(Starting|Started|Stopping|Stopped|Finished|Failed to start) (nightshift\\.service|Nightshift)\\b)")
    private val BAD_END = Regex("Main process exited|Failed with result|OOM killer|^Failed to start")
}
