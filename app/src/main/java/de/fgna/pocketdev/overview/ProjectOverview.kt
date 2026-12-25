package de.fgna.pocketdev.overview

import de.fgna.pocketdev.project.ApkApp
import de.fgna.pocketdev.project.ApkApps
import de.fgna.pocketdev.project.ApkArtifactPath
import de.fgna.pocketdev.workflow.ApkEvidence
import de.fgna.pocketdev.workflow.Revision

enum class StepState { CURRENT, PENDING, BLOCKED, UNKNOWN, NOT_APPLICABLE }

data class Step(val state: StepState, val text: String)

/** The package on this phone. [sha256] is read from the installed file itself, not from what was downloaded. */
sealed interface InstalledApp {
    /** No APK of the project was downloaded yet, so its package name is unknown. */
    data object NoPackage : InstalledApp
    data object Missing : InstalledApp
    data class Found(val sha256: String?) : InstalledApp
}

/** Ordered by how much attention a project needs. */
enum class OverviewStatus(val label: String) {
    BLOCKED("Blocked"),
    SYNC("Sync pending"),
    BUILD("Build pending"),
    INSTALL("Install pending"),
    UNKNOWN("Unknown"),
    CURRENT("Up to date"),
}

/** One of several apps of a project. [used] means that it was downloaded to this phone, so its state matters. */
data class AppSteps(val app: ApkApp, val used: Boolean, val build: Step, val install: Step)

/** [missing] counts the commits of main that the checkout does not have. */
data class ProjectSteps(val sync: Step, val build: Step, val install: Step, val missing: Int = 0) {
    val status: OverviewStatus
        get() = when {
            sync.state == StepState.BLOCKED -> OverviewStatus.BLOCKED
            sync.state == StepState.PENDING -> OverviewStatus.SYNC
            sync.state == StepState.UNKNOWN -> OverviewStatus.UNKNOWN
            build.state == StepState.PENDING -> OverviewStatus.BUILD
            build.state == StepState.UNKNOWN -> OverviewStatus.UNKNOWN
            install.state == StepState.PENDING -> OverviewStatus.INSTALL
            install.state == StepState.UNKNOWN -> OverviewStatus.UNKNOWN
            else -> OverviewStatus.CURRENT
        }

    companion object {
        /** Every app compared by itself. [installed] gets the package name. */
        fun apps(probe: ProjectProbe, apps: List<ApkApp>, evidence: ApkEvidence, installed: (String) -> InstalledApp): List<AppSteps> = apps.map { app ->
            val name = evidence.packages[app.module]
            val steps = of(probe, true, app.path.orEmpty(), evidence, name?.let(installed) ?: InstalledApp.NoPackage)
            AppSteps(app, used = name != null, build = steps.build, install = steps.install)
        }

        /** Compares the checkout, its APK and the installed app with upstream main. What cannot be proven stays unknown. */
        fun of(probe: ProjectProbe, android: Boolean, apkPath: String, evidence: ApkEvidence, installed: InstalledApp): ProjectSteps {
            val none = Step(StepState.NOT_APPLICABLE, "No Android app found")
            val sync = sync(probe)
            if (!android) return ProjectSteps(sync, none, none, probe.behind)
            if (probe.state != ProjectProbe.State.OK) {
                val unknown = Step(StepState.UNKNOWN, "Not compared")
                return ProjectSteps(sync, unknown, unknown)
            }
            return ProjectSteps(sync, build(probe, apkPath, evidence), install(probe, evidence, installed), probe.behind)
        }

        private fun sync(probe: ProjectProbe): Step = when (probe.state) {
            ProjectProbe.State.MISSING -> Step(StepState.UNKNOWN, "The project folder does not exist on the server")
            ProjectProbe.State.NO_GIT -> Step(StepState.UNKNOWN, "Not a Git checkout")
            ProjectProbe.State.NO_REMOTE -> Step(StepState.UNKNOWN, "The checkout has no remote named origin")
            ProjectProbe.State.OFFLINE -> Step(StepState.UNKNOWN, probe.detail.ifBlank { "The repository could not be reached" })
            ProjectProbe.State.OK -> {
                val place = if (probe.branch == probe.main) "" else " · on ${probe.branch.ifEmpty { "no branch" }}"
                val edits = when {
                    !probe.dirty -> ""
                    probe.editedFiles.isEmpty() -> " · local edits"
                    else -> " · local edits in ${probe.editedFiles.first()}" + if (probe.editedFiles.size > 1) " and more" else ""
                }
                val main = "origin/${probe.main}"
                when {
                    probe.unfinished -> Step(StepState.BLOCKED, "A merge or rebase is not finished$place")
                    probe.behind > 0 && probe.ahead > 0 ->
                        Step(StepState.BLOCKED, "Diverged from $main: ${commits(probe.behind)} missing, ${probe.ahead} own$place$edits")
                    probe.behind > 0 -> Step(StepState.PENDING, "${commits(probe.behind)} of $main missing$place$edits")
                    else -> Step(StepState.CURRENT, "Contains $main ${short(probe.upstream)}" +
                        (if (probe.ahead > 0) " · ${commits(probe.ahead)} ahead" else "") + place + edits)
                }
            }
        }

        private fun build(probe: ProjectProbe, apkPath: String, evidence: ApkEvidence): Step {
            if (probe.apks.isEmpty()) return Step(StepState.PENDING, "No APK built yet")
            val path = runCatching { ApkArtifactPath.select(apkPath, probe.apks.keys.toList()) }.getOrNull()
                ?: return Step(StepState.UNKNOWN, "Several APKs, none is chosen")
            val sha256 = probe.apks[path] ?: return Step(StepState.PENDING, "The configured APK does not exist")
            val revision = evidence.revisions[sha256] ?: return Step(StepState.UNKNOWN, "The APK was not built with Get APK")
            if (probe.dirty && revision.clean && revision.commit == probe.head) {
                return Step(StepState.UNKNOWN, "Built from ${short(revision.commit)}, the checkout has local edits")
            }
            return revision.compared(probe, "Built from")
        }

        private fun install(probe: ProjectProbe, evidence: ApkEvidence, installed: InstalledApp): Step = when (installed) {
            InstalledApp.NoPackage -> Step(StepState.UNKNOWN, "No APK was downloaded yet")
            InstalledApp.Missing -> Step(StepState.PENDING, "Not found on this phone")
            is InstalledApp.Found -> evidence.revisions[installed.sha256]?.compared(probe, "Installed from")
                ?: Step(StepState.UNKNOWN, "The installed version has an unknown origin")
        }

        private fun Revision.compared(probe: ProjectProbe, prefix: String): Step = when {
            !clean && commit != probe.head && probe.head.isNotEmpty() -> Step(StepState.PENDING, "$prefix ${short(commit)} with local edits")
            !clean && (edits == null || probe.dirty && probe.edits == null) -> Step(StepState.UNKNOWN, "$prefix ${short(commit)} with local edits")
            // The same commit with the same edits is what the checkout contains now.
            !clean && edits != probe.edits -> Step(StepState.PENDING, "$prefix ${short(commit)}, the local edits have changed since")
            !clean && probe.behind == 0 -> Step(StepState.CURRENT, "$prefix ${short(commit)} with the local edits")
            !clean -> Step(StepState.PENDING, "$prefix ${short(commit)} with local edits")
            // A checkout with own commits contains main as long as nothing is missing.
            commit == probe.upstream || (commit == probe.head && probe.behind == 0) -> Step(StepState.CURRENT, "$prefix ${short(commit)}")
            else -> Step(StepState.PENDING, "$prefix ${short(commit)}")
        }

        private fun short(commit: String) = commit.take(7)
        private fun commits(count: Int) = if (count == 1) "1 commit" else "$count commits"
    }
}

enum class Suggestion { NONE, PULL, GET_APK, INSTALL }

/** One row of the overview. */
data class ProjectOverview(
    val projectId: String,
    val name: String,
    val server: String,
    val android: Boolean,
    val steps: ProjectSteps? = null,
    val mainAtMs: Long? = null,
    val pullRequests: Int? = null,
    val issues: Int? = null,
    val pullRequestsUrl: String? = null,
    val issuesUrl: String? = null,
    /** When the values above were read. */
    val checkedAtMs: Long? = null,
    /** Why the latest check failed. The values above are then older. */
    val error: String? = null,
    /** The first check since the app started is not finished yet. */
    val checking: Boolean = false,
    /** Only filled if there are several. Then [steps] belong to the chosen one. */
    val apps: List<AppSteps> = emptyList(),
) {
    /** Older values are shown, but never counted as the current state. */
    val status: OverviewStatus get() = if (error != null || steps == null) OverviewStatus.UNKNOWN else steps.status

    /** The most urgent state of all apps in use. */
    val overall: OverviewStatus get() = apps.filter { it.used }.map { of(it).status }.ifEmpty { listOf(status) }.min()

    fun of(app: AppSteps): ProjectOverview = copy(steps = steps?.copy(build = app.build, install = app.install), apps = emptyList())

    /** The project as seen by the app with this APK, which may have been chosen after the last check. */
    fun showing(apkPath: String): ProjectOverview {
        val app = apps.firstOrNull { apkPath.isNotBlank() && it.app.module == ApkApps.module(apkPath) } ?: return this
        return of(app).copy(apps = apps)
    }

    /** The one action that would bring the project up to date. Nothing is suggested while the state is unclear. */
    fun suggestion(getApk: Boolean = android): Suggestion {
        val steps = steps.takeIf { error == null } ?: return Suggestion.NONE
        return when {
            steps.sync.state != StepState.PENDING && steps.sync.state != StepState.CURRENT -> Suggestion.NONE
            !getApk -> if (steps.sync.state == StepState.PENDING) Suggestion.PULL else Suggestion.NONE
            steps.sync.state == StepState.PENDING || steps.build.state != StepState.CURRENT -> Suggestion.GET_APK
            steps.install.state != StepState.CURRENT -> Suggestion.INSTALL
            else -> Suggestion.NONE
        }
    }

    /**
     * The same after Get APK has finished on this phone. [installed] tells whether the downloaded APK is installed, null if that is unknown.
     * What was just built needs no other build unless the check found something new.
     */
    fun suggestionAfterGetApk(installed: Boolean?): Suggestion {
        val outdated = steps?.sync?.state == StepState.PENDING || steps?.build?.state == StepState.PENDING
        return if (installed == null || outdated) suggestion(getApk = true) else if (installed) Suggestion.NONE else Suggestion.INSTALL
    }

    /** The status as a sentence, for the project itself. */
    val headline: String get() = when (status) {
        OverviewStatus.CURRENT -> if (android) "Latest APK is installed" else "No new commits on main"
        OverviewStatus.SYNC -> steps!!.missing.let { if (it == 1) "1 new commit on main" else "$it new commits on main" }
        OverviewStatus.BUILD -> "Latest APK is not built yet"
        OverviewStatus.INSTALL -> "Latest APK is not installed yet"
        OverviewStatus.BLOCKED -> "Blocked"
        OverviewStatus.UNKNOWN -> "Status unknown"
    }
}

enum class OverviewSort(val label: String, val descendingFirst: Boolean) {
    MAIN_DATE("Date of main", true),
    STATUS("Status", false),
    NAME("Name", false),
    PULL_REQUESTS("Pull requests", true),
    ISSUES("Issues", true),
}

/** Unknown values are last in both directions; equal ones are sorted by name. */
fun List<ProjectOverview>.sorted(sort: OverviewSort, descending: Boolean): List<ProjectOverview> {
    val key: (ProjectOverview) -> Comparable<Nothing>? = {
        when (sort) {
            OverviewSort.MAIN_DATE -> it.mainAtMs
            OverviewSort.STATUS -> it.overall.takeIf { status -> status != OverviewStatus.UNKNOWN }
            OverviewSort.NAME -> it.name.lowercase()
            OverviewSort.PULL_REQUESTS -> it.pullRequests
            OverviewSort.ISSUES -> it.issues
        }
    }
    val (known, unknown) = partition { key(it) != null }
    val byName = known.sortedBy { it.name.lowercase() }
    @Suppress("UNCHECKED_CAST")
    val order = compareBy<ProjectOverview> { key(it) as Comparable<Any> }
    return byName.sortedWith(if (descending) order.reversed() else order) + unknown.sortedBy { it.name.lowercase() }
}
