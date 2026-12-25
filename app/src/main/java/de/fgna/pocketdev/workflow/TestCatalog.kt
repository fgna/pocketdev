package de.fgna.pocketdev.workflow

import com.google.gson.JsonParser
import de.fgna.pocketdev.checks.CheckPolicy
import de.fgna.pocketdev.project.ProjectCommandBuilder
import java.util.Base64

/** A test that can run before the build. */
data class TestOption(
    val id: String,
    val name: String,
    val command: String,
    /** What to do if the test fails because something was never installed. */
    val hint: String = "",
)

/** The tests of a project: its Test command, the checks from its rules, and tests that are found in its files. */
data class TestCatalog(val options: List<TestOption>, val problem: String? = null) {
    companion object {
        /** The Test command from the project settings. */
        const val PROJECT = "project"
        const val PROJECT_NAME = "Project tests"
        const val EMULATOR_SCRIPT = "scripts/emulator-test.sh"
        private const val RULES = "POCKETDEV_RULES:"
        private const val PLAYWRIGHT = "POCKETDEV_PLAYWRIGHT:"
        private const val PACKAGE = "POCKETDEV_PACKAGE:"
        private const val EMULATOR = "POCKETDEV_EMULATOR"

        fun scan(projectPath: String): String = """
            cd ${ProjectCommandBuilder.shellQuote(projectPath)} 2>/dev/null || { echo 'The project folder does not exist on the server.' >&2; exit 3; }
            cd "@(git rev-parse --show-toplevel 2>/dev/null || pwd)" || exit 1
            if [ -f ${CheckPolicy.FILE} ]; then printf '$RULES%s\n' "@(base64 <${CheckPolicy.FILE} | tr -d '\n')"; fi
            find . -maxdepth 4 -type f -name 'playwright.config.*' -not -path '*/.*/*' -not -path '*/node_modules/*' 2>/dev/null | sort | sed 's/^/$PLAYWRIGHT/'
            find . -maxdepth 4 -type f -name package.json -not -path '*/.*/*' -not -path '*/node_modules/*' 2>/dev/null | sort | head -n 30 | while IFS= read -r file; do
              manager=npm
              for folder in . "@{file%/*}"; do
                if [ -f "@folder/package-lock.json" ]; then manager=npm; elif [ -f "@folder/pnpm-lock.yaml" ]; then manager=pnpm; elif [ -f "@folder/yarn.lock" ]; then manager=yarn; fi
              done
              printf '$PACKAGE%s:%s:%s\n' "@manager" "@(base64 <"@file" | tr -d '\n')" "@file"
            done
            if [ -f $EMULATOR_SCRIPT ]; then echo $EMULATOR; fi
            exit 0
        """.trimIndent().replace("@", "$")

        /** [own] are the Test and Build commands of the project, which need no second entry. */
        fun parse(output: String, hasProjectTests: Boolean, own: List<String>): TestCatalog {
            val lines = output.lines().map { it.trimEnd('\r') }
            fun values(marker: String) = lines.filter { it.startsWith(marker) }.map { it.removePrefix(marker) }
            val rules = values(RULES).firstOrNull()?.let { text -> runCatching { CheckPolicy.parse(String(Base64.getDecoder().decode(text))) } }
            val policy = rules?.getOrNull()
            val options = buildList {
                if (hasProjectTests) add(TestOption(PROJECT, PROJECT_NAME, own.firstOrNull().orEmpty()))
                policy?.checks?.filter { it.command !in own }?.forEach { check ->
                    add(TestOption("check:${check.id}", check.name, check.command, if (policy.setup.isEmpty()) "" else "If packages are missing, run this first: ${policy.setup}"))
                }
                // A repository with rules already says how its web tests are started.
                if (rules == null) values(PACKAGE).map { it.split(':', limit = 3) }.filter { it.size == 3 && hasTestScript(it[1]) }.forEach { (manager, _, file) ->
                    val folder = file.removePrefix("./").substringBeforeLast('/', "")
                    val command = "$manager test"
                    if (folder.isNotEmpty() || command !in own) add(TestOption(
                        "npm:$folder", if (folder.isEmpty()) command else "$command ($folder)", inFolder(folder, command),
                        "If packages are missing, run this first: $manager ${if (manager == "npm") "ci" else "install"}",
                    ))
                }
                if (rules == null) values(PLAYWRIGHT).map { it.removePrefix("./").substringBeforeLast('/', "") }.distinct().forEach { folder ->
                    val command = "npx --no-install playwright test"
                    add(TestOption(
                        "playwright:$folder", if (folder.isEmpty()) "Playwright" else "Playwright ($folder)",
                        inFolder(folder, command),
                        "If Playwright is missing, run this first: npm ci && npx playwright install",
                    ))
                }
                if (EMULATOR in lines && policy?.checks.orEmpty().none { EMULATOR_SCRIPT in it.command }) {
                    add(TestOption("emulator", "Android emulator", "bash $EMULATOR_SCRIPT"))
                }
            }
            return TestCatalog(options, rules?.exceptionOrNull()?.message)
        }

        private fun inFolder(folder: String, command: String) =
            if (folder.isEmpty()) command else "cd ${ProjectCommandBuilder.shellQuote("./$folder")} && $command"

        /** `npm init` writes a placeholder that only fails. */
        private fun hasTestScript(encoded: String): Boolean = runCatching {
            JsonParser.parseString(String(Base64.getDecoder().decode(encoded))).asJsonObject.getAsJsonObject("scripts").get("test").asString
        }.getOrNull().let { !it.isNullOrBlank() && "no test specified" !in it }

        /** Checks are written for the top of the repository, which may be above the project folder. */
        fun atTop(command: String) = "(\ncd \"$(git rev-parse --show-toplevel 2>/dev/null || pwd)\" || exit 1\nexport CI=true\n$command\n)"
    }
}
