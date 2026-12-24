package de.fgna.pocketdev.checks

import org.junit.Assert.*
import org.junit.Test

class MergeGateTest {
    private val revision = MergeRevision("feature", "h1", "main", "b1")

    private fun parse(pull: String = "", checks: String = "", methods: String = """"mergeCommitAllowed":true,"squashMergeAllowed":true,"rebaseMergeAllowed":true,"viewerDefaultMergeMethod":"SQUASH"""") =
        MergeScripts.parse(
            "Welcome\nPOCKETDEV_PULL:" + """{"number":7,"state":"OPEN","isDraft":false,"headRefOid":"h1","baseRefName":"main","mergeStateStatus":"CLEAN","reviewDecision":"","mergeCommit":null,"statusCheckRollup":[$checks]$pull}""" +
                "\nPOCKETDEV_METHODS:{$methods}",
        )!!

    @Test fun gitHubsOwnConditionsAreRespected() {
        assertNull(parse().blocker(revision))
        assertNull(parse(""","reviewDecision":"APPROVED"""").blocker(revision))
        assertNull("optional checks of GitHub may be missing", parse(""","mergeStateStatus":"UNSTABLE"""").blocker(revision))
        val refused = mapOf(
            ""","state":"MERGED"""" to "merged", ""","state":"CLOSED"""" to "closed", ""","isDraft":true""" to "draft",
            ""","headRefOid":"h2"""" to "changed", ""","baseRefName":"other"""" to "other",
            ""","reviewDecision":"REVIEW_REQUIRED"""" to "required review", ""","reviewDecision":"CHANGES_REQUESTED"""" to "asks for changes",
            ""","mergeStateStatus":"BLOCKED"""" to "protection", ""","mergeStateStatus":"BEHIND"""" to "latest main",
            ""","mergeStateStatus":"DIRTY"""" to "conflicts", ""","mergeStateStatus":"UNKNOWN"""" to "still checking", ""","mergeStateStatus":"NEW_ONE"""" to "still checking",
        )
        for ((change, reason) in refused) assertTrue(change, parse(change).blocker(revision).orEmpty().contains(reason))
    }

    @Test fun checksOnGitHubCount() {
        fun blocker(checks: String) = parse(checks = checks).blocker(revision)
        assertNull(blocker("""{"name":"a","status":"COMPLETED","conclusion":"SUCCESS"},{"name":"b","status":"COMPLETED","conclusion":"SKIPPED"},{"context":"c","state":"SUCCESS"}"""))
        assertEquals("Failed on GitHub: a, c", blocker("""{"name":"a","status":"COMPLETED","conclusion":"TIMED_OUT"},{"context":"c","state":"ERROR"}"""))
        assertEquals("Still running on GitHub: a, c", blocker("""{"name":"a","status":"IN_PROGRESS","conclusion":""},{"context":"c","state":"PENDING"}"""))
    }

    @Test fun theUsualMethodOfTheRepositoryIsUsed() {
        assertEquals(MergeMethod.SQUASH, parse().method)
        assertEquals(MergeMethod.MERGE, parse(methods = """"mergeCommitAllowed":true,"squashMergeAllowed":false,"rebaseMergeAllowed":true,"viewerDefaultMergeMethod":"SQUASH"""").method)
        assertNotNull(parse(methods = """"mergeCommitAllowed":false""").blocker(revision))
        assertNull("cut off", MergeScripts.parse("POCKETDEV_PULL:{\"number\":7"))
    }

    @Test fun protectionsAreNeverBypassed() {
        val script = MergeScripts.merge("/app", "me/app", 7, revision, MergeMethod.MERGE)
        assertFalse("--admin" in script || "--auto" in script)
        assertTrue("--match-head-commit" in script)
    }
}
