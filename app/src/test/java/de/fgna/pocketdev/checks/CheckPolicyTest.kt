package de.fgna.pocketdev.checks

import de.fgna.pocketdev.workflow.StageStatus
import org.junit.Assert.*
import org.junit.Test

class CheckPolicyTest {
    private val policy = CheckPolicy.parse(
        """
        {"version": 1, "setup": "npm ci", "lowRisk": ["docs/**", "*.md"], "risky": ["package.json", "db/"],
         "checks": [
           {"id": "unit", "name": "Unit tests", "command": "npm test", "required": true},
           {"id": "types", "command": "npm run types", "quick": true},
           {"id": "e2e", "name": "Browser tests", "command": "npx playwright test", "paths": ["web/**"]}]}
        """,
    )

    private fun of(vararg files: String, failed: Set<String> = emptySet()) = CheckAssessment(policy, files.toList(), failed)

    @Test fun recommendsByChangedFiles() {
        fun recommended(vararg files: String) = of(*files).let { it.recommended to it.selection(it.recommended) }
        assertEquals(CheckLevel.SKIP to emptySet<String>(), recommended("docs/a/b.txt", "README.md", "deep/down/notes.md"))
        assertEquals(CheckLevel.QUICK to setOf("unit", "types"), recommended("server/a.js"))
        assertEquals(CheckLevel.FULL to setOf("unit", "types", "e2e"), recommended("README.md", "web/index.html"))
        assertEquals(CheckLevel.FULL, recommended("package.json").first)
    }

    @Test fun onlyLowRiskChangesMaySkipRequiredChecks() {
        assertNull(of("docs/a.md").refusal(emptySet()))
        assertNull(of("server/a.js").refusal(setOf("unit")))
        assertEquals("Required: Unit tests", of("server/a.js").refusal(setOf("types", "e2e")))
        assertEquals("Required: Unit tests", of("docs/a.md", "server/a.js").refusal(emptySet()))
    }

    @Test fun riskyOrUncertainChangesNeedEverything() {
        val all = setOf("unit", "types", "e2e")
        for (assessment in listOf(
            of("package.json"), of("docs/a.md", "db/deep/schema.sql"), of(CheckPolicy.FILE), of("\"docs/\\303\\244.md\""), of(), CheckAssessment(policy, null),
        )) {
            assertEquals(assessment.reason, all, assessment.required)
            assertEquals(CheckLevel.FULL, assessment.recommended)
            for (level in listOf(CheckLevel.SKIP)) assertNotNull(assessment.refusal(assessment.selection(level)))
        }
    }

    @Test fun aKnownFailureCannotBeSkipped() {
        assertNotNull(of("docs/a.md", failed = setOf("e2e")).refusal(emptySet()))
        assertEquals(setOf("unit", "e2e"), of("server/a.js", failed = setOf("e2e")).required)
    }

    @Test fun patternsStayWithinFolders() {
        fun matches(pattern: String, path: String) = PathPatterns.matches(pattern, path)
        assertTrue(matches("*.md", "a/b.md") && matches("web/*", "web/a") && matches("web/", "web/a/b") && matches("**/x/*.kt", "x/a.kt") && matches("a?c", "abc"))
        assertFalse(matches("web/*", "web/a/b") || matches("*.md", "a.mdx") || matches("docs/**", "my/docs/a") || matches("a.c", "abc") || matches("web/**", "webby/a"))
    }

    @Test fun mistakesInTheRulesAreNotIgnored() {
        fun problem(text: String) = assertThrows(IllegalArgumentException::class.java) { CheckPolicy.parse(text) }.message!!
        val check = """{"id": "a", "command": "b"}"""
        assertTrue(problem("not json").contains("JSON"))
        assertTrue(problem("""{"checks": [$check]}""").contains("version"))
        assertTrue(problem("""{"version": 1, "checks": []}""").contains("no checks"))
        assertTrue(problem("""{"version": 1, "checks": [{"id": "a", "command": "b", "requierd": true}]}""").contains("requierd"))
        assertTrue(problem("""{"version": 1, "checks": [{"id": "a", "command": "b", "required": "yes"}]}""").contains("required"))
        assertTrue(problem("""{"version": 1, "checks": [$check, $check]}""").contains("twice"))
        assertTrue(problem("""{"version": 1, "checks": [{"id": "../a", "command": "b"}]}""").contains("id"))
        assertTrue(problem("""{"version": 1, "checks": [$check], "lowRisk": [""]}""").contains("lowRisk"))
    }

    @Test fun onlyCompleteEvidenceForThisRevisionAllowsAMerge() {
        val now = MergeRevision("feature", "h1", "main", "b1")
        val assessment = of("server/a.js")
        fun result(id: String, status: StageStatus) = CheckResult(id, id, id == "unit", status)
        val run = CheckRun(now, policy.hash, listOf(result("unit", StageStatus.PASSED), result("types", StageStatus.SKIPPED), result("e2e", StageStatus.SKIPPED)), 1, 2, tree = "t")
        assertNull(run.blocker(now, assessment))
        assertNotNull(run.blocker(now.copy(head = "h2"), assessment))
        assertNotNull(run.blocker(now.copy(baseCommit = "b2"), assessment))
        assertNotNull(run.blocker(now, CheckAssessment(policy.copy(setup = "other"), listOf("server/a.js"))))
        assertNotNull(run.blocker(now, of("package.json")))
        assertNotNull(run.copy(finishedAtMs = null).blocker(now, assessment))
        assertNotNull(run.copy(problem = "Stopped").blocker(now, assessment))
        assertNotNull(run.with(result("unit", StageStatus.SKIPPED)).blocker(now, assessment))
        assertNotNull("optional failures count too", run.with(result("types", StageStatus.FAILED)).blocker(now, assessment))
        assertNotNull(run.copy(results = emptyList()).blocker(now, assessment))
    }
}
