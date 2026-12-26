package de.fgna.pocketdev.checks

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import de.fgna.pocketdev.project.ProjectCommandBuilder

enum class MergeMethod(val flag: String, val label: String) {
    MERGE("--merge", "merge commit"),
    SQUASH("--squash", "squash"),
    REBASE("--rebase", "rebase"),
}

/** What GitHub says about a pull request. */
data class PullRequestState(
    val number: Int,
    val state: String,
    val draft: Boolean,
    val head: String,
    val base: String,
    /** GitHub's own verdict, which includes branch protection and required reviews. */
    val mergeState: String,
    /** Empty if the repository asks for no review. */
    val review: String,
    val failing: List<String>,
    val pending: List<String>,
    val method: MergeMethod?,
    val mergeCommit: String? = null,
) {
    /** Why GitHub's side does not allow a merge of [revision], or null. Anything unknown is a reason. */
    fun blocker(revision: MergeRevision): String? = when {
        state != "OPEN" -> "The pull request is ${state.lowercase()}"
        head != revision.head -> "${revision.branch} changed after the checks"
        base != revision.base -> "The pull request now targets $base"
        draft -> "The pull request is a draft"
        review == "CHANGES_REQUESTED" -> "A review asks for changes"
        review == "REVIEW_REQUIRED" -> "A required review is missing"
        failing.isNotEmpty() -> "Failed on GitHub: ${failing.joinToString()}"
        pending.isNotEmpty() -> "Still running on GitHub: ${pending.joinToString()}"
        mergeState == "DIRTY" -> "The branch conflicts with ${revision.base}"
        mergeState == "BEHIND" -> "GitHub requires the branch to contain the latest ${revision.base}"
        mergeState == "BLOCKED" -> "The branch protection on GitHub does not allow this merge yet"
        mergeState !in setOf("CLEAN", "HAS_HOOKS", "UNSTABLE") -> "GitHub is still checking whether this can be merged. Refresh in a moment"
        method == null -> "GitHub allows no way to merge"
        else -> null
    }

    val reviewText get() = when (review) {
        "APPROVED" -> "approved"
        "CHANGES_REQUESTED" -> "changes requested"
        "REVIEW_REQUIRED" -> "required, missing"
        else -> "not required"
    }
}

/** What was merged, and whether it is what the checks saw. */
data class MergeRecord(
    val commit: String,
    val atMs: Long,
    /** Null if nothing was checked or the merged files could not be read. */
    val asChecked: Boolean?,
)

/** Merges through the signed-in gh on the server, so that GitHub's protections and the owner's rights apply. */
internal object MergeScripts {
    private const val PULL = "POCKETDEV_PULL:"
    private const val METHODS = "POCKETDEV_METHODS:"
    private const val TREE = "POCKETDEV_MERGED_TREE:"

    private fun quote(text: String) = ProjectCommandBuilder.shellQuote(text)

    private fun functions(repository: String, number: Int) = """
        export GH_PROMPT_DISABLED=1 NO_COLOR=1
        pull() { gh pr view $number --repo ${quote(repository)} --json number,state,isDraft,headRefOid,baseRefName,mergeStateStatus,reviewDecision,statusCheckRollup,mergeCommit </dev/null | tr -d '\n'; }
    """.trimIndent() + "\n"

    fun state(projectPath: String, repository: String, number: Int): String = CheckScripts.enter(projectPath) + functions(repository, number) + """
        answer="${'$'}(pull)" && [ -n "${'$'}answer" ] || { echo 'GitHub did not answer. Check that gh is signed in on the server.' >&2; exit 5; }
        printf '$PULL%s\n' "${'$'}answer"
        printf '$METHODS%s\n' "${'$'}(gh repo view ${quote(repository)} --json mergeCommitAllowed,squashMergeAllowed,rebaseMergeAllowed,viewerDefaultMergeMethod </dev/null | tr -d '\n')"
    """.trimIndent()

    fun ready(projectPath: String, repository: String, number: Int): String =
        CheckScripts.enter(projectPath) + "GH_PROMPT_DISABLED=1 gh pr ready $number --repo ${quote(repository)} </dev/null >&2"

    /** The title is that of the first own commit. It can be changed on GitHub. */
    fun create(projectPath: String, repository: String, revision: MergeRevision): String = CheckScripts.enter(projectPath) + """
        title="${'$'}(git log --reverse --format=%s ${quote("${revision.baseCommit}..${revision.head}")} -- | head -n 1)"
        GH_PROMPT_DISABLED=1 gh pr create --repo ${quote(repository)} --head ${quote(revision.branch)} --base ${quote(revision.base)} --title "${'$'}{title:-Changes}" --body '' </dev/null >&2
    """.trimIndent()

    /**
     * Merges only if both branches still are what was checked. Safe to repeat after a lost connection: a pull request
     * that is merged already is only reported. Protections are never bypassed.
     */
    fun merge(projectPath: String, repository: String, number: Int, revision: MergeRevision, method: MergeMethod): String =
        CheckScripts.enter(projectPath) + functions(repository, number) + """
        head=${quote(revision.head)} target=${quote(revision.baseCommit)} branch=${quote(revision.branch)} base=${quote(revision.base)}
        merged() { case "${'$'}answer" in *'"state":"MERGED"'*) true ;; *) false ;; esac; }
        answer="${'$'}(pull)"
        [ -n "${'$'}answer" ] || { echo 'GitHub did not answer. Nothing was merged.' >&2; exit 5; }
        if ! merged; then
          now="${'$'}(git ls-remote origin "refs/heads/${'$'}branch" "refs/heads/${'$'}base" </dev/null | cut -f1 | sort)"
          if [ "${'$'}now" != "${'$'}(printf '%s\n%s\n' "${'$'}head" "${'$'}target" | sort)" ]; then
            echo 'A branch changed after the checks. Nothing was merged.' >&2; exit 6
          fi
          gh pr merge $number --repo ${quote(repository)} ${method.flag} --match-head-commit "${'$'}head" </dev/null >&2
          code="${'$'}?"
          answer="${'$'}(pull)"
          if ! merged; then
            [ "${'$'}code" != 0 ] || echo 'GitHub accepted the request, but has not merged yet. Refresh later.' >&2
            exit 7
          fi
        fi
        printf '$PULL%s\n' "${'$'}answer"
        commit="${'$'}(printf '%s' "${'$'}answer" | sed -n 's/.*"mergeCommit":{"oid":"\([0-9a-f]*\)".*/\1/p')"
        if [ -n "${'$'}commit" ]; then
          separate=""
          if git fetch -h 2>&1 | grep -q write-fetch-head; then separate=--no-write-fetch-head; fi
          git -c gc.auto=0 -c maintenance.auto=false fetch --quiet --no-tags ${'$'}{separate:+"${'$'}separate"} --refmap= origin "refs/heads/${'$'}base" </dev/null >&2
          printf '$TREE%s\n' "${'$'}(git rev-parse --verify --quiet "${'$'}commit^{tree}")"
        fi
        exit 0
        """.trimIndent()

    private fun line(output: String, prefix: String) = output.lineSequence().firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()?.ifEmpty { null }

    fun parseTree(output: String) = line(output, TREE)

    fun parse(output: String): PullRequestState? = runCatching {
        val pull = JsonParser.parseString(line(output, PULL)!!).asJsonObject
        val methods = line(output, METHODS)?.let { JsonParser.parseString(it).asJsonObject }
        val checks = (pull.get("statusCheckRollup")?.takeIf { it.isJsonArray }?.asJsonArray ?: emptyList<JsonElement>()).map { it.asJsonObject }
        // Check runs have a status and a conclusion, commit statuses only a state.
        fun JsonObject.result() = text("conclusion").ifEmpty { if (text("status").isNotEmpty() && text("status") != "COMPLETED") "PENDING" else text("state") }
        fun JsonObject.title() = text("name").ifEmpty { text("context") }.ifEmpty { "check" }
        PullRequestState(
            pull.get("number").asInt, pull.text("state"), pull.get("isDraft").asBoolean, pull.text("headRefOid"), pull.text("baseRefName"),
            pull.text("mergeStateStatus"), pull.text("reviewDecision"),
            failing = checks.filter { it.result() !in setOf("SUCCESS", "NEUTRAL", "SKIPPED", "PENDING", "EXPECTED") }.map { it.title() }.distinct(),
            pending = checks.filter { it.result() in setOf("PENDING", "EXPECTED") }.map { it.title() }.distinct(),
            method = methods?.let(::method),
            mergeCommit = pull.get("mergeCommit")?.takeIf { it.isJsonObject }?.asJsonObject?.text("oid")?.ifEmpty { null },
        )
    }.getOrNull()

    private fun method(repository: JsonObject): MergeMethod? {
        val allowed = listOf(MergeMethod.MERGE to "mergeCommitAllowed", MergeMethod.SQUASH to "squashMergeAllowed", MergeMethod.REBASE to "rebaseMergeAllowed")
            .filter { (_, key) -> repository.get(key)?.asBoolean == true }.map { it.first }
        return allowed.firstOrNull { it.name == repository.text("viewerDefaultMergeMethod") } ?: allowed.firstOrNull()
    }

    private fun JsonObject.text(name: String) = get(name)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
}
