package de.fgna.pocketdev.branches

import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.CommandEvent
import de.fgna.pocketdev.ssh.OutputStreamKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GitBranch(val name: String, val current: Boolean, /** False if it only exists on origin. */ val local: Boolean, val changedAtMs: Long?, val subject: String) {
    /** Git refuses to switch if that would touch local edits. */
    val switchCommand: String
        get() = if (local) "git switch ${ProjectCommandBuilder.shellQuote(name)}" else "git switch --track ${ProjectCommandBuilder.shellQuote("origin/$name")}"
}

data class BranchesState(
    val projectId: String,
    /** Null until the server has answered. */
    val branches: List<GitBranch>? = null,
    val loading: Boolean = true,
    val problem: String? = null,
)

/** The branch list of one project. [run] returns null if no sign-in data is stored for its server. */
class ProjectBranches(private val scope: CoroutineScope, private val run: (ProjectConfig, command: String) -> Flow<CommandEvent>?) {
    private val _state = MutableStateFlow<BranchesState?>(null)
    val state: StateFlow<BranchesState?> = _state.asStateFlow()
    private var job: Job? = null

    /** The branches that the server knows already are shown while it asks origin for news. */
    fun open(project: ProjectConfig) {
        job?.cancel()
        _state.value = BranchesState(project.id)
        job = scope.launch {
            var output = ""
            var failure: String? = null
            val events = run(project, BranchScripts.list(project.remotePath))
            if (events == null) failure = "No sign-in data for this server"
            events?.collect { event ->
                when (event) {
                    is CommandEvent.Output -> if (event.stream == OutputStreamKind.STDOUT) {
                        output += event.text
                        BranchScripts.parse(output)?.let { found -> _state.update { it?.copy(branches = found) } }
                    }
                    is CommandEvent.ConnectionFailed -> failure = event.message
                    is CommandEvent.HostKeyTrustRequired -> failure = "Check this server under Servers and confirm its host key first."
                    else -> Unit
                }
            }
            _state.update { it?.copy(loading = false, problem = failure ?: BranchScripts.problem(output)) }
        }
    }

    fun close() {
        job?.cancel()
        _state.value = null
    }
}

internal object BranchScripts {
    private const val END = "POCKETDEV_BRANCHES_END"
    private const val LIVE = "live:"
    private const val PROBLEM = "problem:"

    /** Lists, asks origin and lists again. It updates what Git knows about origin, but no branch and no file. */
    fun list(path: String): String = """
        export GIT_TERMINAL_PROMPT=0
        pocketdev_limit() { if command -v timeout >/dev/null 2>&1; then timeout 45 "__ARGS__"; else "__ARGS__"; fi; }
        pocketdev_branches() {
          git for-each-ref --sort=-committerdate --format='%(HEAD)%09%(refname)%09%(symref)%09%(committerdate:unix)%09%(contents:subject)' refs/heads refs/remotes/origin
          echo $END
        }
        (
          cd ${ProjectCommandBuilder.shellQuote(path)} 2>/dev/null || { echo '${PROBLEM}The project folder does not exist on the server'; exit; }
          git rev-parse --is-inside-work-tree >/dev/null 2>&1 || { echo '${PROBLEM}The project folder is not a Git repository'; exit; }
          pocketdev_branches
          git remote get-url origin >/dev/null 2>&1 || exit
          if answer="@(pocketdev_limit git fetch --quiet origin </dev/null 2>&1)" && answer="@(pocketdev_limit git ls-remote --heads origin </dev/null 2>/dev/null)"; then
            # Branches that were deleted on origin stay known to Git. They are left out, but not removed.
            printf '%s\n' "@answer" | sed 's/^[^[:space:]]*[[:space:]]*refs\/heads\//$LIVE/'
            pocketdev_branches
          else
            printf '${PROBLEM}Origin could not be asked: %s\n' "@(printf '%s\n' "@{answer:-no answer}" | grep . | head -n 1)"
          fi
        )
    """.trimIndent().replace("@", "$").replace("__ARGS__", "$@")

    fun problem(output: String): String? = output.lines().firstOrNull { it.startsWith(PROBLEM) }?.removePrefix(PROBLEM)

    /** The latest complete list, or null if there is none yet. The current branch comes first. */
    fun parse(output: String): List<GitBranch>? {
        val lists = output.split("$END\n").dropLast(1)
        val list = lists.lastOrNull() ?: return null
        val live = list.lines().filter { it.startsWith(LIVE) }.map { it.removePrefix(LIVE).trim() }.toSet().takeIf { lists.size > 1 }
        val refs = list.lines().map { it.split('\t', limit = 5) }.filter { it.size == 5 && it[2].isEmpty() }
        fun branch(fields: List<String>, name: String, local: Boolean) =
            GitBranch(name, fields[0] == "*", local, fields[3].toLongOrNull()?.times(1000), fields[4])
        val local = refs.filter { it[1].startsWith(HEADS) }.map { branch(it, it[1].removePrefix(HEADS), true) }
        val names = local.map { it.name }.toSet()
        val remote = refs.filter { it[1].startsWith(ORIGIN) }.map { branch(it, it[1].removePrefix(ORIGIN), false) }
            .filter { it.name !in names && (live == null || it.name in live) }
        return (local + remote).sortedByDescending { it.changedAtMs ?: 0 }.sortedByDescending { it.current }
    }

    private const val HEADS = "refs/heads/"
    private const val ORIGIN = "refs/remotes/origin/"
}
