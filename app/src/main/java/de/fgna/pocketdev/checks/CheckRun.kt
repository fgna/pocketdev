package de.fgna.pocketdev.checks

import de.fgna.pocketdev.workflow.StageStatus

/** A branch that could be merged. [pullRequest] is null if it has none or if that is unknown. */
data class Candidate(val branch: String, val head: String, val base: String, val pullRequest: Int? = null, val title: String = "", val draft: Boolean = false)

/** Exactly what is checked: [head] merged into [baseCommit]. */
data class MergeRevision(val branch: String, val head: String, val base: String, val baseCommit: String)

data class CheckResult(
    val id: String,
    val name: String,
    val required: Boolean,
    /** PASSED and REUSED count as passed, SKIPPED never does. */
    val status: StageStatus,
    val exitCode: Int? = null,
    val note: String = "",
    val output: String = "",
    val finishedAtMs: Long? = null,
    val durationMs: Long? = null,
    /** Identifies the command and everything it ran with apart from the revision. */
    val configuration: String = "",
) {
    val passed get() = status == StageStatus.PASSED || status == StageStatus.REUSED
}

/** The evidence of one run. It says nothing about any other revision. */
data class CheckRun(
    val revision: MergeRevision,
    val policyHash: String,
    val results: List<CheckResult>,
    val startedAtMs: Long,
    val finishedAtMs: Long? = null,
    val level: String = "",
    val recommended: String = "",
    /** Why these checks were recommended, and why the owner chose others. */
    val rationale: String = "",
    /** Files of the merged state, so that the result can be compared with what lands on the target branch. */
    val tree: String = "",
    /** Checks that failed on this revision, in this or an earlier run, and have not passed since. */
    val openFailures: Set<String> = emptySet(),
    /** Something outside the checks went wrong, for example a merge conflict. */
    val problem: String? = null,
    val pullRequest: Int? = null,
    val title: String = "",
    val merged: MergeRecord? = null,
) {
    fun with(result: CheckResult) = copy(
        results = results.map { if (it.id == result.id) result else it },
        openFailures = if (result.passed) openFailures - result.id else if (result.status == StageStatus.FAILED) openFailures + result.id else openFailures,
    )

    /**
     * Why this run does not allow a merge of [now], or null if it does. Everything that is missing, stale or
     * uncertain counts as a reason.
     */
    fun blocker(now: MergeRevision, assessment: CheckAssessment): String? = when {
        now.head != revision.head || now.branch != revision.branch -> "${now.branch} changed after the checks"
        now.baseCommit != revision.baseCommit || now.base != revision.base -> "${now.base} changed after the checks"
        policyHash != assessment.policy.hash -> "The rules for checks changed"
        problem != null -> problem
        finishedAtMs == null -> "The checks did not finish"
        else -> {
            val open = results.filter { it.status == StageStatus.CANCELLED || it.status == StageStatus.PENDING || it.status == StageStatus.RUNNING }
            val missing = assessment.policy.checks.filter { check -> check.id in assessment.required && results.none { it.id == check.id && it.passed } }
            when {
                openFailures.isNotEmpty() -> "Failed: ${results.filter { it.id in openFailures }.joinToString { it.name }}"
                open.isNotEmpty() -> "Not finished: ${open.joinToString { it.name }}"
                missing.isNotEmpty() -> "Required but not passed: ${missing.joinToString { it.name }}"
                tree.isEmpty() && results.any { it.passed } -> "The checked state is unknown"
                else -> null
            }
        }
    }
}
