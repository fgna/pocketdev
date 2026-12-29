package de.fgna.pocketdev.acceptance

import de.fgna.pocketdev.checks.CheckScripts
import de.fgna.pocketdev.project.ProjectCommandBuilder
import java.util.Base64

/** Reads and updates finished issues and pull requests through the signed-in gh on the server. The REST API treats both alike. */
internal object AcceptanceScripts {
    private const val ISSUES = "POCKETDEV_ISSUES:"
    private const val FIELDS = "{number, title, body, state, state_reason, author_association, pr: (.pull_request != null), merged: .pull_request.merged_at}"
    private const val CHECKOUT = "POCKETDEV_CHECKOUT:"
    private const val DIRTY = "POCKETDEV_DIRTY"
    private const val LATER = "POCKETDEV_LATER:"
    private const val KNOWN = "POCKETDEV_KNOWN"

    /** @ stands for the dollar sign, and __AT__ for @. */
    private fun shell(template: String) = template.trimIndent().replace("@", "$").replace("__AT__", "@")
    private fun quote(text: String) = ProjectCommandBuilder.shellQuote(text)
    private fun encode(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

    /** [installed] is the commit of the app on the phone. Without it, the checkout on the server counts. */
    fun load(projectPath: String, repository: String, installed: String?): String = CheckScripts.enter(projectPath) + shell(
        """
        export GH_PROMPT_DISABLED=1 NO_COLOR=1
        ask() {
          found="@(gh api --paginate "@__AT__" --jq "@fields" </dev/null)" # one line for each page
          [ -n "@found" ] || { echo 'GitHub did not answer. Check that gh is signed in on the server.' >&2; exit 5; }
          printf '%s\n' "@found" | sed 's/^/$ISSUES/'
        }
        fields='[(.items // [.])[] | $FIELDS] | tojson'
        for kind in is:issue 'is:pull-request is:merged'; do
          ask -X GET search/issues -f "q=@kind is:closed in:body "${quote("repo:$repository \"${AcceptanceIssue.SECTION}\"")} -f sort=updated -f per_page=100
        done
        ${if (repository.equals(AcceptanceIssue.OLD_LIST_REPOSITORY, ignoreCase = true)) "ask ${quote("repos/$repository/issues/${AcceptanceIssue.OLD_LIST}")}" else ":"}
        head="@(git rev-parse --verify --quiet HEAD)"
        printf '$CHECKOUT%s\n' "@head"
        [ -z "@(git status --porcelain --untracked-files=no 2>/dev/null | head -n 1)" ] || echo $DIRTY
        tested=${quote(installed.orEmpty())}
        [ -n "@tested" ] || tested="@head"
        main="@(git ls-remote origin HEAD </dev/null | cut -f1)"
        if [ -n "@main" ] && ! git cat-file -e "@main^{commit}" 2>/dev/null; then
          separate=""
          if git fetch -h 2>&1 | grep -q write-fetch-head; then separate=--no-write-fetch-head; fi
          git -c gc.auto=0 -c maintenance.auto=false fetch --quiet --no-tags @{separate:+"@separate"} --refmap= origin HEAD </dev/null >&2
        fi
        if later="@(git log --format=%s "@tested..@main" 2>/dev/null)"; then
          echo $KNOWN
          printf '%s\n' "@later" | sed -n -e 's/^Merge pull request #\([0-9][0-9]*\) .*/$LATER\1/p' -e 's/.* (#\([0-9][0-9]*\))@/$LATER\1/p'
        fi
        exit 0
        """,
    )

    class Loaded(val issues: List<AcceptanceIssue>, val checkout: String?, val dirty: Boolean, /** Merged, but not in the tested version. Null if unknown. */ val later: Set<Int>?)

    fun parse(output: String, repository: String): Loaded? = runCatching {
        val lines = output.lines()
        Loaded(
            lines.filter { it.startsWith(ISSUES) }.also { check(it.isNotEmpty()) }
                .flatMap { AcceptanceIssue.parse(it.removePrefix(ISSUES), repository) }.distinctBy { it.number }.sortedByDescending { it.number },
            lines.firstOrNull { it.startsWith(CHECKOUT) }?.removePrefix(CHECKOUT)?.trim()?.ifEmpty { null },
            DIRTY in lines,
            if (KNOWN in lines) lines.filter { it.startsWith(LATER) }.mapNotNull { it.removePrefix(LATER).trim().toIntOrNull() }.toSet() else null,
        )
    }.getOrNull()

    /**
     * Ticks the passed checks in the record as it is now and adds the comment. If one of them was changed or removed
     * meanwhile, nothing is written. Safe to repeat after a lost connection: [id] keeps the comment from appearing twice.
     */
    fun save(projectPath: String, repository: String, issue: Int, id: String, passed: List<AcceptanceItem>, comment: String): String {
        val record = "repos/$repository/issues/$issue"
        return CheckScripts.enter(projectPath) + shell(
            """
            export GH_PROMPT_DISABLED=1 NO_COLOR=1 LC_ALL=C
            work="@(mktemp -d)" || exit 5
            trap 'rm -rf "@work"' EXIT
            decode() { printf '%s' "@1" | base64 -d; }
            decode ${encode(passed.joinToString("") { "${it.section}\t${it.line}\n" })} > "@work/passed"
            decode ${encode("${comment.trim()}\n\n${marker(id)}\n")} > "@work/comment"
            gh api ${quote(record)} --jq '.body // ""' </dev/null > "@work/old" || { echo 'The issue could not be read. Nothing was saved.' >&2; exit 5; }
            awk -v list="@work/passed" -v left="@work/left" '
              BEGIN { while ((getline line < list) > 0) want[line] = 1 }
              { text = @0; sub(/\r@/, "", text) }
              text ~ /^#+ / { section = text }
              text ~ /^[-*] \[[xX ]\] / {
                open = substr(text, 1, 3) " " substr(text, 5); key = section "\t" open
                if (key in want) { delete want[key]; @0 = substr(@0, 1, 3) "x" substr(@0, 5) }
              }
              { print }
              END { for (key in want) print key > left }
            ' "@work/old" > "@work/new" || exit 5
            if [ -s "@work/left" ]; then echo 'A passed check was changed on GitHub meanwhile. Nothing was saved; refresh first.' >&2; exit 6; fi
            seen="@(gh api --paginate ${quote("$record/comments?per_page=100")} --jq '.[].body' </dev/null)" || { echo 'The issue could not be read. Nothing was saved.' >&2; exit 5; }
            if ! cmp -s "@work/old" "@work/new"; then
              gh api -X PATCH ${quote(record)} -F "body=__AT__@work/new" --silent </dev/null >&2 || exit 7
            fi
            case "@seen" in
              *${quote(marker(id))}*) ;;
              *) gh api ${quote("$record/comments")} -F "body=__AT__@work/comment" --silent </dev/null >&2 || exit 7 ;;
            esac
            exit 0
            """,
        )
    }

    private fun marker(id: String) = "<!-- pocketdev-checks:$id -->"
}
