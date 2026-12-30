package de.fgna.pocketdev.workflow

import de.fgna.pocketdev.project.AndroidSdk
import de.fgna.pocketdev.project.ProjectCommandBuilder

/** Scripts of the Get APK workflow. They run in the login shell, so they avoid globs, which zsh treats as errors. */
internal object ApkWorkflowScripts {
    private const val NOTE = "POCKETDEV_NOTE:"
    private const val SOURCES = "POCKETDEV_SOURCES:"
    private const val SURROUNDINGS = "POCKETDEV_SURROUNDINGS:"
    private const val COMMIT = "POCKETDEV_COMMIT:"
    private const val EDITED = "POCKETDEV_EDITED"
    private const val EDITS = "POCKETDEV_EDITS:"
    private const val APP_EDITS = "POCKETDEV_APP_EDITS:"
    private const val HIDDEN = "Git is told to ignore changes in a file"
    private const val UNKNOWN = "POCKETDEV_UNKNOWN:"
    private const val WRITTEN = "POCKETDEV_WRITTEN:"

    private fun shell(template: String) = template.trimIndent().replace("@", "$").replace("__UPSTREAM__", "@{upstream}")

    private fun enter(projectPath: String) =
        "cd ${ProjectCommandBuilder.shellQuote(projectPath)} 2>/dev/null || { echo 'The project folder does not exist on the server.' >&2; exit 3; }\n"

    /**
     * Defines pocketdev_overlap: which local edits touch files that a fast-forward to @1 changes too. "same:" is a file with
     * exactly the new contents, "blocked:" any other. Reads only. Names with special characters always count as blocked.
     */
    val overlap = shell(
        """
        pocketdev_overlap() { (
          cd "@(git rev-parse --show-toplevel)" || exit
          export GIT_LITERAL_PATHSPECS=1
          {
            { git diff --name-only --no-renames HEAD; git diff --cached --name-only --no-renames HEAD; git ls-files -o --exclude-standard; } | sort -u
            git diff --name-only --no-renames HEAD "@1"
          } 2>/dev/null | sort | uniq -d | while IFS= read -r name; do
            case "@name" in \"*) printf 'blocked:%s\n' "@name"; continue ;; esac
            entry="@(git ls-tree "@1" -- "@name" 2>/dev/null | cut -f1)"
            staged=other
            if git diff --cached --quiet HEAD -- "@name" 2>/dev/null; then staged=old
            elif git diff --cached --quiet "@1" -- "@name" 2>/dev/null; then staged=new; fi
            case "@entry" in 160000*) continue ;; esac
            # Git brings back a file that was only deleted.
            if [ "@staged" = old ] && [ ! -e "@name" ] && [ ! -L "@name" ]; then continue; fi
            if [ "@staged" != other ] && [ -f "@name" ] && [ ! -L "@name" ] && [ "@(git hash-object --path "@name" -- "@name" 2>/dev/null)" = "@{entry##* }" ]; then
              printf 'same:%s\n' "@name"
            else
              printf 'blocked:%s\n' "@name"
            fi
          done
        ); }
        """,
    )

    /** Fast-forwards the current branch if that is safe. Fails without changing anything when it is not. */
    fun update(projectPath: String): String = enter(projectPath) + overlap + "\n" + shell(
        """
        # Files with the new contents are entered in the index, so that Git keeps them instead of refusing. No file is touched.
        pocketdev_accept() { (
          cd "@(git rev-parse --show-toplevel)" || exit
          printf '%s\n' "@1" | sed -n 's/^same://p' | while IFS= read -r name; do
            GIT_LITERAL_PATHSPECS=1 git ls-tree '__UPSTREAM__' -- "@name"
          done | git update-index --add --index-info
        ); }
        if ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then echo '${NOTE}Not a Git checkout'; exit 0; fi
        for state in MERGE_HEAD CHERRY_PICK_HEAD REVERT_HEAD rebase-merge rebase-apply; do
          if [ -e "@(git rev-parse --git-path "@state")" ]; then
            echo 'A merge or rebase is not finished. Complete or abort it first.' >&2; exit 4
          fi
        done
        branch="@(git symbolic-ref --short -q HEAD)" || { echo '${NOTE}No branch is checked out, used as it is'; exit 0; }
        upstream="@(git rev-parse --abbrev-ref --symbolic-full-name '__UPSTREAM__' 2>/dev/null)" ||
          { printf '${NOTE}%s has no upstream branch\n' "@branch"; exit 0; }
        remote="@(git config --get "branch.@branch.remote")"
        if [ "@remote" != . ] && ! GIT_TERMINAL_PROMPT=0 git fetch --quiet "@remote" </dev/null >&2; then
          printf 'Could not check %s for changes.\n' "@upstream" >&2; exit 5
        fi
        ahead="@(git rev-list --count '__UPSTREAM__..HEAD')"
        behind="@(git rev-list --count 'HEAD..__UPSTREAM__')"
        if [ "@behind" = 0 ]; then
          if [ "@ahead" = 0 ]; then printf '${NOTE}%s is up to date\n' "@branch"
          else printf '${NOTE}%s is up to date, not pushed: %s\n' "@branch" "@ahead"; fi
        elif [ "@ahead" != 0 ]; then
          printf '%s and %s have diverged (own commits: %s, new: %s). Merge or rebase first. Nothing was changed.\n' "@branch" "@upstream" "@ahead" "@behind" >&2
          exit 4
        fi
        edits=""
        if [ "@behind" != 0 ]; then edits="@(pocketdev_overlap '__UPSTREAM__')"; fi
        blocked="@(printf '%s\n' "@edits" | sed -n 's/^blocked://p' | head -n 3 | tr '\n' ' ')"
        if [ -n "@edits" ] && [ -z "@blocked" ]; then pocketdev_accept "@edits"; fi
        if [ "@behind" = 0 ]; then :
        elif git -c merge.autoStash=false merge --ff-only --quiet '__UPSTREAM__' </dev/null >&2; then
          printf '${NOTE}%s updated, new commits: %s\n' "@branch" "@behind"
        else
          printf 'Local edits are in the way of new commits (%s). Commit or undo them first, or use Resolve. Nothing was changed. %s\n' "@behind" "@{blocked:+Files: @blocked}" >&2
          exit 4
        fi
        """,
    )

    /** Prints the commit of the checkout, or nothing without one. */
    fun head(projectPath: String): String = enter(projectPath) + "git rev-parse -q --verify HEAD 2>/dev/null\nexit 0"

    fun note(output: String): String = output.lineSequence().lastOrNull { it.startsWith(NOTE) }?.removePrefix(NOTE)?.trim().orEmpty()

    /** Defines pocketdev_files and pocketdev_edits. The second one identifies the local edits by their contents and runs in the top folder. */
    val edits = shell(
        """
        pocketdev_hash() { sha256sum | cut -d' ' -f1; }
        pocketdev_gradle_folder() { [ -e "@1/build.gradle" ] || [ -e "@1/build.gradle.kts" ] || [ -e "@1/settings.gradle" ] || [ -e "@1/settings.gradle.kts" ]; }
        # Reads names from git ls-files and prints a hash for each file that is not a build output.
        pocketdev_files() {
          while IFS= read -r name; do
            case "@name" in
              \"*) echo '${UNKNOWN}A file name has special characters'; continue ;;
              .gradle/|*/.gradle/|.kotlin/|*/.kotlin/|.idea/|*/.idea/|.cxx/|*/.cxx/|.externalNativeBuild/|*/.externalNativeBuild/|.cache/|*/.cache/) continue ;;
              target/) if [ -e Cargo.toml ]; then continue; fi ;;
              */target/) if [ -e "@{name%target/}Cargo.toml" ]; then continue; fi ;;
              build/) if pocketdev_gradle_folder .; then continue; fi ;;
              */build/) if pocketdev_gradle_folder "@{name%build/}"; then continue; fi ;;
            esac
            case "@name" in
              */)
                files="@(find "./@name" -type d \( -name .gradle -o -name .kotlin -o -name .cxx -o \( -name build -exec sh -c 'test -e "@1/../build.gradle" || test -e "@1/../build.gradle.kts"' _ {} \; \) \) -prune -o \( -type f -o -type l \) -print 2>/dev/null | head -n 3001)"
                if [ "@(printf '%s\n' "@files" | wc -l)" -gt 3000 ]; then
                  printf '${UNKNOWN}%s has too many files to check\n' "@name"
                else
                  find "./@name" -type d \( -name .gradle -o -name .kotlin -o -name .cxx -o \( -name build -exec sh -c 'test -e "@1/../build.gradle" || test -e "@1/../build.gradle.kts"' _ {} \; \) \) -prune -o \( -type f -o -type l \) -exec sha256sum {} + 2>&1 | sort
                fi ;;
              *) sha256sum "./@name" 2>&1 ;;
            esac
          done
        }
        # @1 is the answer of pocketdev_files for the untracked files. Prints nothing if some of them cannot be compared.
        pocketdev_edits() {
          if printf '%s\n' "@1" | grep -q '^$UNKNOWN'; then return 0; fi
          { git diff HEAD --binary --no-ext-diff --no-textconv --no-color; printf '%s\n' "@1"; } | pocketdev_hash
        }
        # The same for only the folder @1, which is relative to the current one.
        pocketdev_app_edits() {
          if [ -z "@(git status --porcelain -- "@1" | head -n 1)" ]; then echo ${Revision.NO_EDITS}; return 0; fi
          files="@(git ls-files -o --exclude-standard --directory --no-empty-directory -- "@1" | pocketdev_files)"
          if printf '%s\n' "@files" | grep -q '^$UNKNOWN'; then return 0; fi
          { git diff HEAD --binary --no-ext-diff --no-textconv --no-color -- "@1"; printf '%s\n' "@files"; } | pocketdev_hash
        }
        """,
    )

    /**
     * Hashes everything a build can depend on: commit, branch, local edits, untracked and ignored files, environment,
     * Java, SDK packages and the user's Gradle settings. Build outputs are left out. Contents count, not timestamps.
     */
    fun fingerprint(projectPath: String, command: String, appFolder: String = ""): String =
        enter(projectPath) + "pocketdev_app=${ProjectCommandBuilder.shellQuote(appFolder)}\n" + AndroidSdk.prepare(command) + "\n" + edits + "\n" + fingerprint

    private val fingerprint = shell(
        """
        export GIT_OPTIONAL_LOCKS=0
        if ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
          echo '${UNKNOWN}Not a Git checkout'
          exit 0
        fi
        if ! git rev-parse -q --verify HEAD >/dev/null; then
          echo '${UNKNOWN}The project has no commit yet'
          exit 0
        fi
        if [ -n "@pocketdev_app" ]; then printf '$APP_EDITS%s\n' "@(pocketdev_app_edits "@pocketdev_app")"; fi
        cd "@(git rev-parse --show-toplevel)" || exit 1
        printf '$COMMIT%s\n' "@(git rev-parse HEAD)"
        [ -z "@(git status --porcelain | head -n 1)" ] || echo $EDITED
        [ ! -e .gitmodules ] || echo '${UNKNOWN}Submodules are not checked'
        [ -z "@(git ls-files -v | grep '^[a-zS]' | head -n 1)" ] || echo '$UNKNOWN$HIDDEN'
        if git grep -qE 'SNAPSHOT|mavenLocal|latest\.(release|integration)|[0-9.:]\+["'"'"']|includeBuild.*\.\./' -- '*.gradle' '*.gradle.kts' '*.versions.toml' 2>/dev/null; then
          echo '${UNKNOWN}Dependencies can change without a new version'
        fi
        untracked="@(git ls-files -o --exclude-standard --directory --no-empty-directory | pocketdev_files)"
        ignored="@(git ls-files -oi --exclude-standard --directory --no-empty-directory | pocketdev_files)"
        printf '%s\n%s\n' "@untracked" "@ignored" | grep '^$UNKNOWN' | head -n 1
        printf '$EDITS%s\n' "@(pocketdev_edits "@untracked")"
        sources="@({ git rev-parse HEAD; git symbolic-ref -q HEAD; git diff HEAD --binary --no-ext-diff --no-textconv --no-color; printf '%s\n' "@untracked"; } | pocketdev_hash)"
        gradle_home="@{GRADLE_USER_HOME:-@HOME/.gradle}"
        surroundings="@({
          printf '%s\n' "@ignored" "@POCKETDEV_ANDROID_SDK"
          uname -sm
          env | grep -vE '^(SSH_|XDG_|DBUS_|SYSTEMD_|JOURNAL_|INVOCATION_|MEMORY_PRESSURE|WSL|POCKETDEV|GIT_OPTIONAL_LOCKS|_=|SHLVL=|PWD=|OLDPWD=|TERM)' | sort
          if [ -n "@JAVA_HOME" ]; then "@JAVA_HOME/bin/java" -version 2>&1; else java -version 2>&1; fi
          if [ -n "@POCKETDEV_ANDROID_SDK" ]; then find "@POCKETDEV_ANDROID_SDK/" -maxdepth 3 -name source.properties -exec sha256sum {} + 2>/dev/null | sort; fi
          for file in "@gradle_home/gradle.properties" "@gradle_home/init.gradle" "@gradle_home/init.gradle.kts"; do
            if [ -f "@file" ]; then sha256sum "@file"; fi
          done
          if [ -d "@gradle_home/init.d" ]; then find "@gradle_home/init.d/" -type f -exec sha256sum {} + | sort; fi
        } | pocketdev_hash)"
        printf '$SOURCES%s\n$SURROUNDINGS%s\n' "@sources" "@surroundings"
        """,
    )

    fun parseFingerprint(output: String, appFolder: String = ""): Fingerprint {
        val lines = output.lines()
        fun value(prefix: String) = lines.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)?.trim()?.ifBlank { null }
        val sources = value(SOURCES)
        val surroundings = value(SURROUNDINGS)
        return Fingerprint(sources, surroundings, value(UNKNOWN)
            ?: if (sources == null || surroundings == null) "The project state could not be read" else null,
            // A file hidden from Git could differ from the commit unnoticed.
            value(COMMIT)?.takeIf { value(UNKNOWN)?.startsWith(HIDDEN) != true }?.let { Revision(it, EDITED !in lines, value(EDITS).takeIf { EDITED in lines }, appFolder, value(APP_EDITS)) })
    }

    /** SHA-256, project-relative path and time of the last change of every APK that can be chosen. */
    fun listApks(projectPath: String, configured: String): String = enter(projectPath) + findApks +
        "\npocketdev_apks | while IFS= read -r apk; do if [ -n \"\$apk\" ]; then pocketdev_apk \"\$apk\"; fi; done\n" +
        (if (configured.isBlank()) "" else ProjectCommandBuilder.shellQuote(configured).let {
            "if [ -f $it ] && { pocketdev_has_module $it || [ -z \"\$(pocketdev_apks)\" ]; }; then pocketdev_apk $it; fi\n"
        }) +
        "exit 0"

    /**
     * Defines pocketdev_apks. After changing to a branch without some app, Git leaves the build folder of that app
     * behind. Its APK is not offered as long as there is another one, because no build renews it.
     */
    val findApks = shell(
        """
        pocketdev_apk() { sha256sum -- "@1"; printf '$WRITTEN%s %s\n' "@(date -r "@1" +%s.%N 2>/dev/null)" "@1"; }
        pocketdev_has_module() {
          case "@1" in */build/outputs/apk/*) ls -A "./@{1%%/build/outputs/apk/*}" | grep -qvxE 'build|[.]gradle|[.]kotlin|[.]cxx' ;; *) true ;; esac
        }
        pocketdev_apks() {
          found="@(find . -type f -name '*.apk' -path '*/build/outputs/apk/*' -print | sort)"
          kept="@(printf '%s\n' "@found" | while IFS= read -r apk; do if [ -n "@apk" ] && pocketdev_has_module "@apk"; then printf '%s\n' "@apk"; fi; done)"
          printf '%s\n' "@{kept:-@found}"
        }
        """,
    )

    /** When a file was written, in the time zone of the server. */
    fun modified(projectPath: String, path: String): String = enter(projectPath) +
        "date -r ${ProjectCommandBuilder.shellQuote("./$path")} '+%Y-%m-%d %H:%M' 2>/dev/null\nexit 0"

    fun parseApks(output: String): Map<String, String> = output.lineSequence()
        .mapNotNull { Regex("^([0-9a-f]{64}) [ *](?:\\./)?(.+)$").matchEntire(it.trimEnd('\r')) }
        .associate { it.groupValues[2] to it.groupValues[1] }.toSortedMap()

    /** When each APK of [listApks] was written, without those for which the server could not tell. */
    fun parseWritten(output: String): Map<String, String> = output.lineSequence()
        .mapNotNull { Regex("^$WRITTEN([0-9.]+) (?:\\./)?(.+)$").matchEntire(it.trimEnd('\r')) }
        .associate { it.groupValues[2] to it.groupValues[1] }
}
