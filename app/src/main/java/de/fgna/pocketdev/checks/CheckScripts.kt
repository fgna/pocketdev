package de.fgna.pocketdev.checks

import com.google.gson.JsonParser
import de.fgna.pocketdev.project.AndroidSdk
import de.fgna.pocketdev.project.ProjectCommandBuilder
import java.util.Base64

/**
 * Scripts that find, prepare and check a candidate. The project folder and its refs stay as they are: only missing
 * commits are added to its object store. They run in the login shell, so they avoid globs, which zsh treats as errors.
 */
internal object CheckScripts {
    private const val BRANCH = "POCKETDEV_BRANCH:"
    private const val DEFAULT = "POCKETDEV_DEFAULT:"
    private const val PULLS = "POCKETDEV_PULLS:"
    private const val HEAD = "POCKETDEV_HEAD:"
    private const val BASE = "POCKETDEV_BASE:"
    private const val FILE = "POCKETDEV_FILE:"
    private const val MANY = "POCKETDEV_MANY"
    private const val POLICY = "POCKETDEV_POLICY:"
    private const val PROPOSED = "POCKETDEV_PROPOSED:"
    private const val TOOLS = "POCKETDEV_TOOLS:"
    private const val FOLDER = "POCKETDEV_FOLDER:"
    private const val PREFIX = "POCKETDEV_PREFIX:"
    private const val COMMIT = "POCKETDEV_COMMIT:"
    private const val TREE = "POCKETDEV_TREE:"
    private const val MAXIMUM_FILES = 3000

    /** Values are inserted last and quoted, because they may contain any character, also @. */
    private fun shell(template: String, vararg values: Pair<String, String>) =
        values.fold(template.trimIndent().replace("@", "$")) { script, (name, value) -> script.replace("<<$name>>", quote(value)) }
    private fun quote(text: String) = ProjectCommandBuilder.shellQuote(text)

    private fun enter(projectPath: String) =
        "cd ${quote(projectPath)} 2>/dev/null || { echo 'The project folder does not exist on the server.' >&2; exit 3; }\n" + shell(
            """
            export GIT_OPTIONAL_LOCKS=0 GIT_TERMINAL_PROMPT=0
            git rev-parse --is-inside-work-tree >/dev/null 2>&1 || { echo 'The project folder is not a Git checkout.' >&2; exit 3; }
            git remote get-url origin >/dev/null 2>&1 || { echo 'The project has no remote called origin.' >&2; exit 3; }
            """,
        ) + "\n"

    /** Lists branches and, if gh is signed in, pull requests. Those from forks are left out: their code is not trusted. */
    fun candidates(projectPath: String, gitHubRepository: String?): String = enter(projectPath) +
        "git ls-remote --symref origin HEAD 'refs/heads/*' </dev/null | sed -n -e 's/^ref: refs\\/heads\\/\\(.*\\)[[:space:]]HEAD\$/$DEFAULT\\1/p' -e 's/^\\([0-9a-f]\\{40,64\\}\\)[[:space:]]refs\\/heads\\//$BRANCH\\1 /p' | grep . ||\n" +
        "  { echo 'The branches could not be read from origin.' >&2; exit 5; }\n" +
        (if (gitHubRepository == null) "" else
            "if command -v gh >/dev/null 2>&1 && pulls=\"\$(gh pr list --repo ${quote(gitHubRepository)} --state open --limit 100 " +
                "--json number,title,headRefName,headRefOid,baseRefName,isDraft,isCrossRepository </dev/null 2>/dev/null | tr -d '\\n')\"; then printf '$PULLS%s\\n' \"\$pulls\"; fi\n") +
        "exit 0"

    data class Found(val candidates: List<Candidate>, val main: String, /** False if pull requests could not be read. */ val pullRequests: Boolean)

    fun parseCandidates(output: String): Found {
        val lines = output.lines()
        val branches = lines.filter { it.startsWith(BRANCH) }.mapNotNull { line ->
            line.removePrefix(BRANCH).trim().split(' ', limit = 2).takeIf { it.size == 2 }?.let { it[1] to it[0] }
        }.toMap()
        val main = lines.firstOrNull { it.startsWith(DEFAULT) }?.removePrefix(DEFAULT)?.trim()?.ifBlank { null } ?: "main"
        val pulls = lines.firstOrNull { it.startsWith(PULLS) }?.removePrefix(PULLS)?.let { text ->
            runCatching {
                JsonParser.parseString(text).asJsonArray.map { it.asJsonObject }.filter { !it.get("isCrossRepository").asBoolean }.map {
                    Candidate(
                        it.get("headRefName").asString, it.get("headRefOid").asString, it.get("baseRefName").asString,
                        it.get("number").asInt, it.get("title").asString, it.get("isDraft").asBoolean,
                    )
                }
            }.getOrNull()
        }
        val withPull = pulls.orEmpty().map { it.branch }.toSet()
        val rest = (branches - withPull - main).map { (branch, head) -> Candidate(branch, head, main) }
        return Found(pulls.orEmpty().sortedByDescending { it.pullRequest } + rest.sortedBy { it.branch }, main, pulls != null)
    }

    /** Reads the current commits of both branches from the server, what differs, and the rules for checks. */
    fun describe(projectPath: String, branch: String, base: String): String = enter(projectPath) + shell(
        """
        branch=<<branch>> base=<<base>>
        answer="@(git ls-remote origin "refs/heads/@branch" "refs/heads/@base" </dev/null)" || { echo 'The branches could not be read from origin.' >&2; exit 5; }
        commit() { printf '%s\n' "@answer" | while read -r sha name; do if [ "@name" = "refs/heads/@1" ]; then echo "@sha"; fi; done; }
        head="@(commit "@branch")" target="@(commit "@base")"
        for name in "@branch:@head" "@base:@target"; do
          if [ -z "@{name##*:}" ]; then printf 'The branch %s no longer exists.\n' "@{name%:*}" >&2; exit 4; fi
        done
        separate=""
        if git fetch -h 2>&1 | grep -q write-fetch-head; then separate=--no-write-fetch-head; fi
        for name in "@branch:@head" "@base:@target"; do
          sha="@{name##*:}"
          if ! git cat-file -e "@sha^{commit}" 2>/dev/null; then
            git -c gc.auto=0 -c maintenance.auto=false fetch --quiet --no-tags @{separate:+"@separate"} --refmap= origin "refs/heads/@{name%:*}" </dev/null >&2
          fi
          git cat-file -e "@sha^{commit}" 2>/dev/null || { printf 'The new commits of %s could not be read. Try again.\n' "@{name%:*}" >&2; exit 5; }
        done
        git merge-base "@target" "@head" >/dev/null || { printf '%s and %s have no common history.\n' "@branch" "@base" >&2; exit 4; }
        printf '$HEAD%s\n$BASE%s\n' "@head" "@target"
        if [ "@(git diff --no-renames --name-only "@target...@head" | head -n ${MAXIMUM_FILES + 1} | wc -l)" -gt $MAXIMUM_FILES ]; then
          echo $MANY
        else
          git -c core.quotePath=true diff --no-renames --name-only "@target...@head" | sed 's/^/$FILE/'
        fi
        for side in "$POLICY@target" "$PROPOSED@head"; do
          if git cat-file -e "@{side#*:}:${CheckPolicy.FILE}" 2>/dev/null; then
            printf '%s%s\n' "@{side%%:*}:" "@(git show "@{side#*:}:${CheckPolicy.FILE}" | base64 | tr -d '\n')"
          fi
        done
        exit 0
        """, "branch" to branch, "base" to base,
    )

    /** [policy] and [proposed] are the rules on the target branch and on the candidate, null where there are none. */
    data class Description(val head: String, val baseCommit: String, val files: List<String>?, val policy: String?, val proposed: String?)

    fun parseDescription(output: String): Description? {
        val lines = output.lines()
        fun value(prefix: String) = lines.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()
        fun text(prefix: String) = value(prefix)?.let { String(Base64.getDecoder().decode(it), Charsets.UTF_8) }
        return Description(
            value(HEAD) ?: return null, value(BASE) ?: return null,
            if (MANY in lines) null else lines.filter { it.startsWith(FILE) }.map { it.removePrefix(FILE) },
            text(POLICY), text(PROPOSED),
        )
    }

    /** Hashes the programs and the environment that checks run with. */
    fun tools(projectPath: String): String = enter(projectPath) + shell(
        """
        printf '$TOOLS%s\n' "@({
          uname -sm
          env | grep -vE '^(SSH_|XDG_|DBUS_|SYSTEMD_|JOURNAL_|INVOCATION_|MEMORY_PRESSURE|WSL|POCKETDEV|GIT_|_=|SHLVL=|PWD=|OLDPWD=|TERM)' | sort
          if [ -n "@JAVA_HOME" ]; then "@JAVA_HOME/bin/java" -version 2>&1; else java -version 2>&1; fi
          for program in node npm python3; do if command -v "@program" >/dev/null 2>&1; then "@program" --version 2>&1; fi; done
        } </dev/null | sha256sum | cut -d' ' -f1)"
        """,
    )

    fun parseTools(output: String): String? = output.lines().firstOrNull { it.startsWith(TOOLS) }?.removePrefix(TOOLS)?.trim()?.ifBlank { null }

    /**
     * Creates a fresh copy with the state that a merge would create. It shares the commits of the project, but has its
     * own configuration, no hooks and none of the untracked files, such as local settings or real data.
     */
    fun prepare(projectPath: String, projectId: String, run: String, revision: MergeRevision): String = enter(projectPath) + shell(
        """
        head=<<head>> target=<<target>> base=<<base>>
        top="@(git rev-parse --show-toplevel)" || exit 3
        prefix="@(git rev-parse --show-prefix)"
        parent="@{XDG_CACHE_HOME:-@HOME/.cache}/pocketdev/checks/"<<project>>
        dir="@parent/"<<run>>
        mkdir -p "@parent" || exit 1
        # Copies of failed runs stay for a day, so that their results can be looked at.
        find "@parent" -mindepth 1 -maxdepth 1 -type d -mmin +1440 -exec rm -rf {} + 2>/dev/null
        common="@(cd "@top" && cd "@(git rev-parse --git-common-dir)" && pwd)" || exit 1
        origin="@(git remote get-url origin)"
        format="@(git rev-parse --show-object-format 2>/dev/null)"
        case "@format" in sha256) git init --quiet --template= --object-format=sha256 "@dir" ;; *) git init --quiet --template= "@dir" ;; esac || exit 1
        cd "@dir" || exit 1
        mkdir -p .git/objects/info
        printf '%s\n' "@common/objects" > .git/objects/info/alternates
        if [ -f "@common/shallow" ]; then cp "@common/shallow" .git/shallow; fi
        git config core.hooksPath /dev/null
        git config gc.auto 0
        git remote add origin "@origin"
        git update-ref "refs/remotes/origin/@base" "@target" || exit 1
        if git merge-base --is-ancestor "@target" "@head"; then
          git checkout --quiet --detach "@head" </dev/null >&2 || exit 1
        else
          git checkout --quiet --detach "@target" </dev/null >&2 || exit 1
          if ! git -c user.name=PocketDev -c user.email=<<email>> -c commit.gpgSign=false merge --quiet --no-ff -m 'PocketDev check' "@head" </dev/null >&2; then
            printf 'The branch conflicts with %s. Merge %s into it first.\n' "@base" "@base" >&2
            cd / && rm -rf "@dir"
            exit 4
          fi
        fi
        printf '$FOLDER%s\n$PREFIX%s\n$COMMIT%s\n$TREE%s\n' "@dir" "@prefix" "@(git rev-parse HEAD)" "@(git rev-parse 'HEAD^{tree}')"
        """,
        "head" to revision.head, "target" to revision.baseCommit, "base" to revision.base, "project" to projectId, "run" to run,
        "email" to "pocketdev@localhost",
    )

    /** [prefix] is the project's place in the repository, empty if that is its top. */
    data class Prepared(val folder: String, val prefix: String, val commit: String, val tree: String)

    fun parsePrepared(output: String): Prepared? {
        fun value(prefix: String) = output.lines().firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()?.ifBlank { null }
        return Prepared(value(FOLDER) ?: return null, value(PREFIX).orEmpty(), value(COMMIT) ?: return null, value(TREE) ?: return null)
    }

    /**
     * Runs [command] in the copy. Every command starts with exactly the tracked files of the candidate, whatever an
     * earlier one changed, at the top of the repository or [inProject] folder. Nobody can answer questions, so there is no input and sudo works only without a password.
     */
    fun command(projectPath: String, prepared: Prepared, command: String, inProject: Boolean): String =
        // The copy has no local.properties, so the SDK that it names is passed on.
        "cd ${quote(projectPath)} || exit 3\n${AndroidSdk.prepare(command)}\n" + shell(
            """
            if [ -n "@POCKETDEV_ANDROID_SDK" ]; then export ANDROID_HOME="@POCKETDEV_ANDROID_SDK" ANDROID_SDK_ROOT="@POCKETDEV_ANDROID_SDK"; fi
            cd <<folder>> && git reset --quiet --hard <<commit>> || { echo 'The copy for the checks is gone.' >&2; exit 3; }
            export CI=true
            sudo() { command sudo -n "@__AT__"; }
            """,
            "folder" to prepared.folder, "commit" to prepared.commit,
        ).replace("__AT__", "@") + "\n" + (if (inProject && prepared.prefix.isNotEmpty()) "cd ${quote(prepared.prefix)} || exit 3\n" else "") + "{\n$command\n} </dev/null"

    fun remove(prepared: Prepared) = "rm -rf ${quote(prepared.folder)}"
}
