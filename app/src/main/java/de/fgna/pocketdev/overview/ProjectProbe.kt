package de.fgna.pocketdev.overview

import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.workflow.ApkWorkflowScripts

/** What the server reported about one checkout. */
data class ProjectProbe(
    val state: State,
    /** The error of Git if [state] is not [State.OK]. */
    val detail: String = "",
    /** The name of the upstream main branch. */
    val main: String = "main",
    val upstream: String = "",
    val upstreamAtMs: Long? = null,
    val head: String = "",
    /** Empty if no branch is checked out. */
    val branch: String = "",
    val ahead: Int = 0,
    val behind: Int = 0,
    val dirty: Boolean = false,
    val unfinished: Boolean = false,
    val apks: Map<String, String> = emptyMap(),
    /** Null if the GitHub command line tool is missing or not signed in on the server. */
    val pullRequests: Int? = null,
    val issues: Int? = null,
) {
    enum class State { OK, MISSING, NO_GIT, NO_REMOTE, OFFLINE }
}

/** One script for all projects of a server. It fetches, but never changes a branch, the index or a file. */
internal object ProjectProbeScript {
    data class Request(val id: String, val path: String, val android: Boolean, val apkPath: String, val gitHubRepository: String?)

    private const val PROJECT = "POCKETDEV_PROJECT:"
    private const val END = "POCKETDEV_PROJECT_END"

    fun build(requests: List<Request>): String = functions + "\n" + requests.joinToString("\n") { request ->
        val arguments = listOf(request.path, request.gitHubRepository.orEmpty()).joinToString(" ", transform = ProjectCommandBuilder::shellQuote)
        "echo ${ProjectCommandBuilder.shellQuote(PROJECT + request.id)}\npocketdev_overview $arguments\n" +
            (if (request.android) "(\n${ApkWorkflowScripts.listApks(request.path, request.apkPath)}\n) 2>/dev/null\n" else "") + "echo $END"
    } + "\nexit 0"

    // Runs in the login shell: no globs and no unquoted variables, which zsh treats differently.
    private val functions = """
        export GIT_OPTIONAL_LOCKS=0 GIT_TERMINAL_PROMPT=0
        pocketdev_limit() { if command -v timeout >/dev/null 2>&1; then timeout 45 "__ARGS__"; else "__ARGS__"; fi; }
        pocketdev_overview() { (
          cd "@1" 2>/dev/null || { echo state:MISSING; exit; }
          git rev-parse --is-inside-work-tree >/dev/null 2>&1 || { echo state:NO_GIT; exit; }
          if [ -n "@2" ] && command -v gh >/dev/null 2>&1; then
            pocketdev_limit gh api graphql -f owner="@{2%%/*}" -f name="@{2#*/}" -f query='query(@owner:String!,@name:String!){repository(owner:@owner,name:@name){pullRequests(states:OPEN){totalCount} issues(states:OPEN){totalCount}}}' \
              --jq '.data.repository | "counts:\(.pullRequests.totalCount) \(.issues.totalCount)"' </dev/null 2>/dev/null
          fi
          git remote get-url origin >/dev/null 2>&1 || { echo state:NO_REMOTE; exit; }
          main=main
          if ! git show-ref -q --verify refs/remotes/origin/main; then
            default="@(git symbolic-ref --short -q refs/remotes/origin/HEAD)"
            if [ -n "@default" ]; then main="@{default#origin/}"; fi
          fi
          printf 'main:%s\n' "@main"
          if ! error="@(pocketdev_limit git fetch --quiet origin "+refs/heads/@{main}:refs/remotes/origin/@main" </dev/null 2>&1)"; then
            printf 'state:OFFLINE\ndetail:%s\n' "@(printf '%s\n' "@error" | grep . | head -n 1)"
            exit
          fi
          echo state:OK
          printf 'upstream:%s\n' "@(git log -1 --format='%H %ct' "refs/remotes/origin/@main" --)"
          printf 'head:%s\n' "@(git rev-parse -q --verify HEAD)"
          printf 'branch:%s\n' "@(git symbolic-ref --short -q HEAD)"
          printf 'distance:%s\n' "@(git rev-list --left-right --count "HEAD...refs/remotes/origin/@main" 2>/dev/null)"
          if [ -n "@(git status --porcelain 2>/dev/null | head -n 1)" ]; then echo dirty:yes; fi
          for state in MERGE_HEAD CHERRY_PICK_HEAD REVERT_HEAD rebase-merge rebase-apply; do
            if [ -e "@(git rev-parse --git-path "@state")" ]; then echo unfinished:yes; fi
          done
        ); }
    """.trimIndent().replace("@", "$").replace("__ARGS__", "$@")

    /** Projects whose report is incomplete, for example after a lost connection, are left out. */
    fun reports(output: String): Map<String, String> = output.split(PROJECT).drop(1).filter { "\n$END" in it }.associate { section ->
        section.substringBefore('\n').trim() to section.substringAfter('\n').substringBefore(END)
    }

    fun probe(report: String): ProjectProbe {
        val values = report.lines().filter { ':' in it }.associate { it.substringBefore(':') to it.substringAfter(':').trim() }
        fun numbers(key: String) = values[key].orEmpty().split(Regex("\\s+")).mapNotNull(String::toIntOrNull).takeIf { it.size == 2 }
        val distance = numbers("distance")
        val upstream = values["upstream"].orEmpty().split(' ')
        val state = ProjectProbe.State.entries.firstOrNull { it.name == values["state"] }
        val readable = state != ProjectProbe.State.OK || (distance != null && upstream.size == 2)
        return ProjectProbe(
            state = state?.takeIf { readable } ?: ProjectProbe.State.OFFLINE,
            detail = if (readable) values["detail"].orEmpty() else "The branches could not be compared.",
            main = values["main"] ?: "main",
            upstream = upstream.first(), upstreamAtMs = upstream.getOrNull(1)?.toLongOrNull()?.times(1000),
            head = values["head"].orEmpty(), branch = values["branch"].orEmpty(),
            ahead = distance?.get(0) ?: 0, behind = distance?.get(1) ?: 0,
            dirty = "dirty" in values, unfinished = "unfinished" in values,
            apks = ApkWorkflowScripts.parseApks(report),
            pullRequests = numbers("counts")?.get(0), issues = numbers("counts")?.get(1),
        )
    }
}
