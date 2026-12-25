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
    private const val FIND = "PATH=\"@HOME/.local/bin:@PATH\"; export PATH; " +
        "command -v nightshift >/dev/null 2>&1 || { echo 'Nightshift is not installed on this server.' >&2; exit 3; }"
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

    /** Adds a repository to Nightshift's configuration or removes it. The board restarts then, so this waits until it answers again. */
    fun repository(name: String, add: Boolean): String {
        require(RepositoryEndpoint.validName(name)) { "$name is no GitHub repository." }
        return """
            $FIND
            nightshift ${if (add) "add" else "remove"} -- ${ProjectCommandBuilder.shellQuote(name)} </dev/null || exit 4
            $WAIT_FOR_BOARD
        """.trimIndent().replace("@", "$")
    }

    /**
     * Pulls the folder from which Nightshift was installed and repeats its setup, which also restarts the board.
     * Refuses before changing anything if the folder is not exactly what setup.sh once installed.
     */
    fun update(): String = """
        $FIND
        tool="@(readlink -f "@(command -v nightshift)")"
        dir="@{tool%/.venv/bin/nightshift}"
        if [ "@dir" = "@tool" ] || [ ! -f "@dir/scripts/setup.sh" ] || ! cd "@dir"; then
          echo 'PocketDev can only update a Nightshift that was installed with its scripts/setup.sh.' >&2; exit 4
        fi
        export GIT_TERMINAL_PROMPT=0
        branch="@(git symbolic-ref --quiet --short HEAD)"
        [ "@branch" = main ] || { echo "Not updated: @dir is on the branch @{branch:-(none)} instead of main." >&2; exit 4; }
        changes="@(git status --porcelain --untracked-files=no)" || exit 4
        [ -z "@changes" ] || { echo "Not updated: @dir has local changes." >&2; exit 4; }
        # A run holds this lock, whoever started it.
        lock="@{XDG_DATA_HOME:-@HOME/.local/share}/nightshift/lock"
        if [ -e "@lock" ] && ! flock -n "@lock" true; then echo 'Not updated: a run is active.' >&2; exit 4; fi
        git pull --ff-only --quiet </dev/null || exit 4
        bash scripts/setup.sh </dev/null 2>&1
        $WAIT_FOR_BOARD
    """.trimIndent().replace("@", "$")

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

    fun log(output: String): String = output.lineSequence().filter { it.startsWith(LOG) }.joinToString("\n") { it.removePrefix(LOG) }
}
