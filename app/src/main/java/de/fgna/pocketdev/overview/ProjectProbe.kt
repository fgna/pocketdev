package de.fgna.pocketdev.overview

import com.google.gson.JsonParser
import de.fgna.pocketdev.project.ScriptApp
import de.fgna.pocketdev.project.ProjectCommandBuilder
import de.fgna.pocketdev.workflow.ApkWorkflowScripts
import de.fgna.pocketdev.workflow.ServerUpdateRunner

data class IncomingPullRequest(val number: Int, val title: String)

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
    /** Identifies the local edits by their contents, if that is possible. */
    val edits: String? = null,
    /** Some of the files with local edits. */
    val editedFiles: List<String> = emptyList(),
    /** Edited files on main that the missing commits change differently. */
    val blockedFiles: List<String> = emptyList(),
    /** Edited files on main that already have the contents of the missing commits. Get APK accepts them, a plain pull does not. */
    val sameFiles: List<String> = emptyList(),
    val unfinished: Boolean = false,
    /** Only looked up if the branch and main have both moved on. */
    val own: OwnCommits = OwnCommits(),
    val apks: Map<String, String> = emptyMap(),
    /** Whether the Gradle files use the Android plugin, or null if that was not checked. */
    val androidPlugin: Boolean? = null,
    val scriptApp: ScriptApp? = null,
    /** Null if the GitHub command line tool is missing or not signed in on the server. */
    val pullRequests: Int? = null,
    val issues: Int? = null,
    /** The app folder that was compared, and its local edits. */
    val appFolder: String = "",
    val appEdits: String? = null,
    /** Main brings a script that updates the part on the server. */
    val serverScript: Boolean = false,
    /** The checkout itself brings a script that restarts the part on the server. */
    val restartScript: Boolean = false,
    /** What changed since the commits of interest. A commit that the repository does not have is missing. */
    val since: Map<String, Since> = emptyMap(),
    /** Merged PRs associated with commits in HEAD..upstream, resolved by the signed-in server tool. */
    val incomingPullRequests: List<IncomingPullRequest> = emptyList(),
) {
    /** [missing] counts the commits of upstream main that came later. [app] tells whether the app folder is different, null without one. */
    data class Since(val missing: Int, val app: Boolean?)

    /** What became of the commits that main does not have. */
    data class OwnCommits(
        /** Main has the same changes already, for example after a squash merge. */
        val contained: Boolean = false,
        /** Some of the files in which a merge would conflict. */
        val conflicts: List<String> = emptyList(),
        val pushed: Pushed = Pushed.UNKNOWN,
        val pullRequest: Int? = null,
    )

    enum class Pushed { YES, NO, /** The branch on origin has commits that are missing here. */ OTHER, UNKNOWN }

    enum class State { OK, MISSING, NO_GIT, NO_REMOTE, OFFLINE }
}

/** One script for all projects of a server. It reads new commits, but never changes a ref, the index or a file. */
internal object ProjectProbeScript {
    data class Request(val id: String, val path: String, val android: Boolean, val apkPath: String, val gitHubRepository: String?, val appFolder: String = "", val commits: List<String> = emptyList())

    private const val PROJECT = "POCKETDEV_PROJECT:"
    private const val END = "POCKETDEV_PROJECT_END"

    /** So many projects are checked at the same time. */
    private const val PARALLEL = 4

    fun build(requests: List<Request>): String {
        val names = requests.indices.map { "pocketdev_project_$it" }
        val projects = requests.zip(names) { request, name ->
            val arguments = (listOf(request.path, request.gitHubRepository.orEmpty(), request.appFolder) + request.commits).joinToString(" ", transform = ProjectCommandBuilder::shellQuote)
            "$name() {\necho ${ProjectCommandBuilder.shellQuote(PROJECT + request.id)}\npocketdev_overview $arguments\npocketdev_script ${ProjectCommandBuilder.shellQuote(request.path)}\n" +
                (if (request.android) "pocketdev_android ${ProjectCommandBuilder.shellQuote(request.path)}\n(\n${ApkWorkflowScripts.listApks(request.path, request.apkPath)}\n) 2>/dev/null\n" else "pocketdev_gradle ${ProjectCommandBuilder.shellQuote(request.path)}\n") + "echo $END\n}"
        }
        // Each report goes through a file of its own, so that reports never mix.
        val batches = names.chunked(PARALLEL).joinToString("\n") { batch ->
            batch.joinToString("\n") { "$it >\"\$pocketdev_reports/$it\" &" } + "\nwait\ncat " + batch.joinToString(" ") { "\"\$pocketdev_reports/$it\"" }
        }
        return (listOf(functions, ApkWorkflowScripts.edits, ApkWorkflowScripts.overlap) + projects + listOf(
            "(", "pocketdev_reports=\"\$(mktemp -d 2>/dev/null)\"", "if [ -n \"\$pocketdev_reports\" ]; then",
            "trap 'rm -rf \"\$pocketdev_reports\"' EXIT", batches, "else", names.joinToString("\n").ifEmpty { ":" }, "fi", ")", "exit 0",
        )).joinToString("\n")
    }

    // Runs in the login shell: no globs and no unquoted variables, which zsh treats differently.
    private val functions = """
        export GIT_OPTIONAL_LOCKS=0 GIT_TERMINAL_PROMPT=0
        pocketdev_limit() { if command -v timeout >/dev/null 2>&1; then timeout 45 "__ARGS__"; else "__ARGS__"; fi; }
        pocketdev_android() { (
          cd "@1" 2>/dev/null || exit
          if [ -n "@(find . -maxdepth 5 -type f \( -name '*.gradle' -o -name '*.gradle.kts' -o -name '*.versions.toml' \) -not -path '*/.*/*' -not -path '*/node_modules/*' -exec grep -lE 'com\.android|libs\.plugins\.android' {} + 2>/dev/null | head -n 1)" ]; then
            echo android:yes
          else
            echo android:no
          fi
        ); }
        # An ordinary Android app in a project that is not set up for one.
        pocketdev_gradle() { (
          cd "@1" 2>/dev/null || exit
          [ -n "@(find . -maxdepth 4 -name gradlew -type f -not -path '*/.*/*' -not -path '*/node_modules/*' 2>/dev/null | head -n 1)" ] || exit
          if [ "@(pocketdev_android "@1")" = android:yes ]; then echo gradleapp:yes; fi
        ); }
        pocketdev_script_found() {
          printf 'script:%s\n' "@1"
          test=test.sh
          case "@1" in */*) test="@{1%/*}/test.sh" ;; esac
          if [ -f "@test" ]; then printf 'scripttest:%s\n' "@test"; fi
        }
        # A script counts only if Git knows it and it builds an APK, not just a browser version.
        pocketdev_script() { (
          cd "@1" 2>/dev/null || exit
          if [ ! -f project.godot ] || ! grep -q '^platform="Android"' export_presets.cfg 2>/dev/null; then
            # Without a wrapper of its own, a script may call Gradle in an embedded project. With several it is not clear which one.
            [ -z "@(find . -maxdepth 4 -name gradlew -not -path '*/.*/*' -not -path '*/node_modules/*' 2>/dev/null | head -n 1)" ] || exit
            build="@(git ls-files -- '*.sh' 2>/dev/null | while IFS= read -r script; do
              code="@(grep -v '^[[:space:]]*#' "@script" 2>/dev/null)"
              case "@code" in *gradlew*) ;; *) continue ;; esac
              if printf '%s\n' "@code" | grep -qE '(^|[^A-Za-z0-9_-])assemble([A-Z]|[^A-Za-z0-9]|@)' && printf '%s\n' "@code" | grep -q '[.]apk'; then printf '%s\n' "@script"; fi
            done)"
            if [ "@(printf '%s\n' "@build" | grep -c .)" = 1 ]; then pocketdev_script_found "@build"; fi
            exit
          fi
          build="@(git ls-files -- '*.sh' 2>/dev/null | while IFS= read -r script; do
            if grep -qE -e '--export-(release|debug)' "@script" 2>/dev/null && grep -q '[.]apk' "@script"; then printf '%s\n' "@script"; fi
          done | head -n 1)"
          [ -n "@build" ] || exit
          pocketdev_script_found "@build"
          printf 'scriptapk:%s\n' "@(sed -n '/^platform="Android"/,/^\[/s/^export_path="\(.*[.]apk\)"/\1/p' export_presets.cfg | head -n 1)"
        ); }
        # The merge is only tried out in the object store. Git before 2.38 cannot do that and says nothing.
        pocketdev_own() { (
          branch="@(git symbolic-ref --short -q HEAD)"
          if [ -z "@branch" ] || [ "@branch" = "@2" ]; then exit; fi
          if git merge-base --is-ancestor "@1" HEAD 2>/dev/null || git merge-base --is-ancestor HEAD "@1" 2>/dev/null; then exit; fi
          merged="@(git merge-tree --write-tree --name-only --no-messages "@1" HEAD 2>/dev/null)"
          case "@?" in
            0) if [ "@merged" = "@(git rev-parse "@1^{tree}")" ]; then echo contained:yes; fi ;;
            1) printf '%s\n' "@merged" | sed 1d | head -n 3 | sed 's/^/conflict:/' ;;
          esac
          if answer="@(pocketdev_limit git ls-remote origin "refs/heads/@branch" </dev/null 2>/dev/null)"; then
            remote="@(printf '%s\n' "@answer" | cut -f1 | head -n 1)"
            if [ -z "@remote" ]; then echo pushed:NO
            elif [ "@remote" = "@(git rev-parse HEAD)" ]; then echo pushed:YES
            elif git merge-base --is-ancestor "@remote" HEAD 2>/dev/null; then echo pushed:NO
            else echo pushed:OTHER; fi
          fi
          if [ -n "@3" ] && command -v gh >/dev/null 2>&1; then
            pocketdev_limit gh pr list --repo "@3" --head "@branch" --base "@2" --state all --limit 20 --json number,state,headRefOid \
              --jq '.[] | "\(.state) \(.number) \(.headRefOid)"' </dev/null 2>/dev/null | while read -r result number sha; do
              case "@result" in
                OPEN) printf 'pull:%s\n' "@number" ;;
                MERGED) if git merge-base --is-ancestor HEAD "@sha" 2>/dev/null; then echo contained:yes; fi ;;
              esac
            done
          fi
        ); }
        pocketdev_incoming() { (
          [ -n "@1" ] && command -v gh >/dev/null 2>&1 || exit
          # Only commits missing in this checkout are queried, never a list of open PRs.
          commits="@(git rev-list "HEAD..@2" 2>/dev/null)"
          [ -n "@commits" ] || exit
          objects="@(printf '%s\n' "@commits" | while IFS= read -r sha; do
            printf 'c%s:object(oid:"%s"){... on Commit{associatedPullRequests(first:100){nodes{number title merged baseRefName repository{nameWithOwner}}}}}' "@sha" "@sha"
          done)"
          # Batch the commit lookups into one authenticated request. JSON keeps titles on one report line.
          if incoming="@(pocketdev_limit gh api graphql -f owner="@{1%%/*}" -f name="@{1#*/}" -f branch="refs/heads/@3" \
            -f query="query(\@owner:String!,\@name:String!,\@branch:String!){repository(owner:\@owner,name:\@name){nameWithOwner ref(qualifiedName:\@branch){name} @objects}}" \
            --jq '.data.repository as @repo | @repo | to_entries[] | select(.key | startswith("c")) | .value.associatedPullRequests.nodes[]? | select(.merged and .baseRefName == @repo.ref.name and .repository.nameWithOwner == @repo.nameWithOwner) | "incoming:\({number,title} | tojson)"' </dev/null 2>/dev/null)"; then
            printf '%s\n' "@incoming"
          fi
        ); }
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
          # No ref and no FETCH_HEAD is written, because a pull may run in this checkout at the same time.
          if ! answer="@(pocketdev_limit git ls-remote origin "refs/heads/@main" </dev/null 2>&1)"; then
            printf 'state:OFFLINE\ndetail:%s\n' "@(printf '%s\n' "@answer" | grep . | head -n 1)"
            exit
          fi
          upstream="@(printf '%s\n' "@answer" | sed -n 's/^\([0-9a-f]\{40,64\}\)[[:space:]].*/\1/p' | head -n 1)"
          if [ -z "@upstream" ]; then printf 'state:OFFLINE\ndetail:origin has no branch %s\n' "@main"; exit; fi
          if ! git cat-file -e "@upstream^{commit}" 2>/dev/null; then
            # Git before 2.29 always writes FETCH_HEAD.
            separate=""
            if git fetch -h 2>&1 | grep -q write-fetch-head; then separate=--no-write-fetch-head; fi
            error="@(pocketdev_limit git -c gc.auto=0 -c maintenance.auto=false fetch --quiet --no-tags @{separate:+"@separate"} --refmap= origin "refs/heads/@main" </dev/null 2>&1)"
            if ! git cat-file -e "@upstream^{commit}" 2>/dev/null; then
              printf 'state:OFFLINE\ndetail:%s\n' "@(printf '%s\n' "@{error:-The new commits could not be read}" | grep . | head -n 1)"
              exit
            fi
          fi
          echo state:OK
          printf 'upstream:%s\n' "@(git log -1 --format='%H %ct' "@upstream" --)"
          printf 'head:%s\n' "@(git rev-parse -q --verify HEAD)"
          printf 'branch:%s\n' "@(git symbolic-ref --short -q HEAD)"
          printf 'distance:%s\n' "@(git rev-list --left-right --count "HEAD...@upstream" 2>/dev/null)"
          pocketdev_incoming "@2" "@upstream" "@main"
          pocketdev_own "@upstream" "@main" "@2"
          if git cat-file -e "@upstream:./${ServerUpdateRunner.SCRIPT}" 2>/dev/null; then echo serverscript:yes; fi
          if [ -f "${ServerUpdateRunner.RESTART}" ]; then echo restartscript:yes; fi
          edited="@(git status --porcelain 2>/dev/null | head -n 2)"
          if [ -n "@edited" ]; then
            echo dirty:yes
            printf '%s\n' "@edited" | sed 's/^.. /edited:/'
            (
              cd "@(git rev-parse --show-toplevel)" || exit
              if [ "@(git symbolic-ref --short -q HEAD)" = "@main" ] && git merge-base --is-ancestor HEAD "@upstream"; then pocketdev_overlap "@upstream"; fi
              printf 'edits:%s\n' "@(pocketdev_edits "@(git ls-files -o --exclude-standard --directory --no-empty-directory | pocketdev_files)")"
            ) 2>/dev/null
          fi
          folder="@3"
          shift 3
          if [ -n "@folder" ]; then printf 'appfolder:%s\nappedits:%s\n' "@folder" "@(pocketdev_app_edits "@folder" 2>/dev/null)"; fi
          target="@upstream"
          if git merge-base --is-ancestor "@upstream" HEAD 2>/dev/null; then target=HEAD; fi
          for commit in "__ARGS__"; do
            if git cat-file -e "@commit^{commit}" 2>/dev/null; then
              app=""
              if [ -n "@folder" ]; then
                if git diff --quiet "@commit" "@target" -- "@folder" 2>/dev/null; then app=same; else app=changed; fi
              fi
              printf 'since:%s %s %s\n' "@commit" "@(git rev-list --count "@commit..@upstream")" "@app"
            fi
          done
          for state in MERGE_HEAD CHERRY_PICK_HEAD REVERT_HEAD rebase-merge rebase-apply; do
            if [ -e "@(git rev-parse --git-path "@state")" ]; then echo unfinished:yes; fi
          done
        ); }
    """.trimIndent().replace("@", "$").replace("__ARGS__", "$@")

    /** Projects whose report is incomplete, for example after a lost connection, are left out. */
    fun reports(output: String): Map<String, String> = output.split(Regex("(?m)^$PROJECT")).drop(1).filter { "\n$END" in it }.associate { section ->
        section.substringBefore('\n').trim() to section.substringAfter('\n').substringBefore("\n$END")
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
            dirty = "dirty" in values, edits = values["edits"]?.ifBlank { null },
            editedFiles = report.lines().filter { it.startsWith("edited:") }.map { it.removePrefix("edited:").trim() }, unfinished = "unfinished" in values,
            blockedFiles = report.lines().filter { it.startsWith("blocked:") }.map { it.removePrefix("blocked:").trim() },
            sameFiles = report.lines().filter { it.startsWith("same:") }.map { it.removePrefix("same:").trim() },
            own = ProjectProbe.OwnCommits(
                "contained" in values, report.lines().filter { it.startsWith("conflict:") }.map { it.removePrefix("conflict:").trim() },
                ProjectProbe.Pushed.entries.firstOrNull { it.name == values["pushed"] } ?: ProjectProbe.Pushed.UNKNOWN, values["pull"]?.toIntOrNull(),
            ),
            apks = ApkWorkflowScripts.parseApks(report), androidPlugin = values["android"]?.let { it == "yes" },
            scriptApp = values["script"]?.let { ScriptApp(it, values["scripttest"].orEmpty(), values["scriptapk"].orEmpty()) } ?: ScriptApp.GRADLE.takeIf { "gradleapp" in values },
            pullRequests = numbers("counts")?.get(0), issues = numbers("counts")?.get(1),
            appFolder = values["appfolder"].orEmpty(), appEdits = values["appedits"]?.ifBlank { null }, serverScript = "serverscript" in values, restartScript = "restartscript" in values,
            since = report.lines().filter { it.startsWith("since:") }.mapNotNull { line ->
                val fields = line.removePrefix("since:").trim().split(' ')
                val missing = fields.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
                fields[0] to ProjectProbe.Since(missing, fields.getOrNull(2)?.let { it == "changed" })
            }.toMap(),
            incomingPullRequests = report.lineSequence().filter { it.startsWith("incoming:") }.mapNotNull { line ->
                runCatching {
                    val json = JsonParser.parseString(line.removePrefix("incoming:")).asJsonObject
                    IncomingPullRequest(json.get("number").asInt, json.get("title").asString)
                        .takeIf { it.number > 0 && it.title.isNotBlank() }
                }.getOrNull()
            }.distinctBy { it.number }.toList(),
        )
    }
}
