package de.fgna.pocketdev.overview

import de.fgna.pocketdev.project.ApkApp
import de.fgna.pocketdev.project.ApkApps
import de.fgna.pocketdev.project.ApkArtifactPath
import de.fgna.pocketdev.project.ScriptApp
import de.fgna.pocketdev.workflow.ApkEvidence
import de.fgna.pocketdev.workflow.Revision

enum class StepState { CURRENT, PENDING, BLOCKED, UNKNOWN, NOT_APPLICABLE }

/** [by] is only set for an installation that PocketDev did not make. */
data class Step(val state: StepState, val text: String, val by: OtherInstaller? = null, val help: BranchHelp? = null)

/** Drafts only. Never put a filename, diagnostic or arbitrary ref from the checkout into a shell command. */
data class BranchHelp(val main: String, val canSwitch: Boolean, val canSetAside: Boolean = false) {
    private val safeMain = main.takeIf { it.matches(Regex("[A-Za-z0-9_][A-Za-z0-9_./-]*")) }
    val switchCommand = safeMain?.takeIf { canSwitch }?.let { "git switch --no-guess -- '$it'" }
    /** The edits stay in the stash. */
    val setAsideCommand = "git stash push --include-untracked && git pull --ff-only".takeIf { canSetAside }
    private val target = safeMain?.let { "origin/$it" } ?: "the remote default branch"
    private val task = "Inspect git status and the current branch first. Resolve the divergence, unfinished merge or rebase, or local edits that block new commits " +
        "with $target on the working branch. Keep our changes and upstream changes. Never discard local edits. " +
        "Run the project tests. Do not push or merge into the default branch. Stop and ask if unsure."
    val claude = "claude '$task'"
    val codex = "codex '$task'"
}

/** Another app on this phone that installs apps, such as an app store. */
data class OtherInstaller(val name: String, val atMs: Long)

/** The package on this phone. [sha256] is read from the installed file itself, not from what was downloaded. */
sealed interface InstalledApp {
    /** No APK of the project was downloaded yet, so its package name is unknown. */
    data object NoPackage : InstalledApp
    data object Missing : InstalledApp
    data class Found(val sha256: String?, val by: OtherInstaller? = null) : InstalledApp
}

/** Ordered by how much attention a project needs. */
enum class OverviewStatus(val label: String) {
    BLOCKED("Blocked"),
    BRANCH("Open branch"),
    SYNC("Sync pending"),
    SERVER("Server update pending"),
    BUILD("Build pending"),
    INSTALL("Install pending"),
    UNKNOWN("Unknown"),
    CURRENT("Up to date"),
}

/** One of several apps of a project. [used] means that it was downloaded to this phone, so its state matters. */
data class AppSteps(val app: ApkApp, val used: Boolean, val build: Step, val install: Step, val localApk: String? = null)

/** The branch of a checkout that main has left behind, and the one thing to do with it. */
data class OwnBranch(val name: String, val next: Suggestion)

/** The part of a project that runs on the server. [commit] is null if PocketDev has never updated it. */
data class ServerPart(val commit: String?)

/**
 * [missing] counts the commits of main that the checkout does not have. [server] is null if no part of the project runs on the server.
 * With [appFolder], new commits do not always need a new APK. [restart] tells whether the checkout can restart its part on the server.
 */
data class ProjectSteps(val sync: Step, val build: Step, val install: Step, val missing: Int = 0, val server: Step? = null, val appFolder: Boolean = false, val branch: OwnBranch? = null, val testsFailed: Boolean = false, val folderMissing: Boolean = false, val restart: Boolean = false) {
    val status: OverviewStatus
        get() = when {
            sync.state == StepState.BLOCKED -> OverviewStatus.BLOCKED
            branch != null -> OverviewStatus.BRANCH
            // Updating the server also updates the checkout.
            server?.state == StepState.PENDING -> OverviewStatus.SERVER
            sync.state == StepState.PENDING -> OverviewStatus.SYNC
            sync.state == StepState.UNKNOWN || server?.state == StepState.UNKNOWN -> OverviewStatus.UNKNOWN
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
        fun of(probe: ProjectProbe, android: Boolean, apkPath: String, evidence: ApkEvidence, installed: InstalledApp, server: ServerPart? = null): ProjectSteps {
            val none = Step(StepState.NOT_APPLICABLE, "No Android app found")
            val sync = sync(probe, android).let { step ->
                if (step.state != StepState.BLOCKED) step else step.copy(help = BranchHelp(
                    probe.main, !probe.unfinished && !probe.dirty && probe.branch.isNotEmpty() && probe.branch != probe.main,
                    canSetAside = !probe.unfinished && probe.ahead == 0 && inTheWay(probe, android).isNotEmpty(),
                ))
            }
            val branch = branch(probe)
            val running = server?.let { server(probe, it) }
            val missing = probe.state == ProjectProbe.State.MISSING
            if (!android) return ProjectSteps(sync, none, none, probe.behind, running, branch = branch, folderMissing = missing)
            if (probe.state != ProjectProbe.State.OK) {
                val unknown = Step(StepState.UNKNOWN, "Not compared")
                return ProjectSteps(sync, unknown, unknown, server = running, folderMissing = missing)
            }
            val testsFailed = evidence.failedTests?.let { failed ->
                failed.commit == probe.head && probe.behind == 0 && failed.clean == !probe.dirty &&
                    (failed.clean || failed.edits != null && failed.edits == probe.edits)
            } == true
            return ProjectSteps(sync, build(probe, apkPath, evidence), install(probe, evidence, installed), probe.behind, running, probe.appFolder.isNotEmpty(), branch, testsFailed)
        }

        private fun branch(probe: ProjectProbe): OwnBranch? {
            if (probe.state != ProjectProbe.State.OK || probe.unfinished || probe.behind == 0 || probe.ahead == 0) return null
            val next = when {
                probe.branch.isEmpty() || probe.branch == probe.main -> null
                probe.own.contained -> Suggestion.PULL
                probe.own.conflicts.isNotEmpty() -> null
                probe.own.pushed == ProjectProbe.Pushed.NO -> Suggestion.PUSH_BRANCH
                probe.own.pushed == ProjectProbe.Pushed.YES -> Suggestion.CHECK_BRANCH
                else -> null
            }
            return next?.let { OwnBranch(probe.branch, it) }
        }

        /** Without an app, only a plain pull is offered. It also refuses files that already have the new contents. */
        private fun inTheWay(probe: ProjectProbe, android: Boolean) = if (android || probe.blockedFiles.isNotEmpty()) probe.blockedFiles else probe.sameFiles

        private fun sync(probe: ProjectProbe, android: Boolean): Step = when (probe.state) {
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
                val conflicts = probe.own.conflicts
                val behind = " · ${commits(probe.behind)} of $main missing$edits"
                val pull = probe.own.pullRequest?.let { " · pull request #$it" }.orEmpty()
                when (branch(probe)?.next) {
                    Suggestion.PULL -> Step(StepState.PENDING, "${probe.branch} is already in $main$edits")
                    Suggestion.PUSH_BRANCH -> Step(StepState.PENDING, "${probe.branch} is not pushed yet$pull$behind")
                    Suggestion.CHECK_BRANCH -> Step(StepState.PENDING, "${probe.branch} is not merged yet$pull$behind")
                    else -> when {
                        probe.unfinished -> Step(StepState.BLOCKED, "A merge or rebase is not finished$place")
                        probe.behind > 0 && conflicts.isNotEmpty() -> Step(
                            StepState.BLOCKED,
                            "${probe.branch} conflicts with $main in ${conflicts.take(2).joinToString()}${if (conflicts.size > 2) " and more" else ""}$pull$edits",
                        )
                        probe.behind > 0 && probe.ahead > 0 ->
                            Step(StepState.BLOCKED, "Diverged from $main: ${commits(probe.behind)} missing, ${probe.ahead} own$place$edits")
                        probe.behind > 0 && inTheWay(probe, android).isNotEmpty() -> inTheWay(probe, android).let { files ->
                            Step(StepState.BLOCKED, "Local edits in ${files.take(2).joinToString()}${if (files.size > 2) " and more" else ""} are in the way of ${if (probe.behind == 1) "1 new commit" else "${probe.behind} new commits"}")
                        }
                        probe.behind > 0 -> Step(StepState.PENDING, "${commits(probe.behind)} of $main missing$place$edits")
                        else -> Step(StepState.CURRENT, "Contains $main ${short(probe.upstream)}" +
                            (if (probe.ahead > 0) " · ${commits(probe.ahead)} ahead" else "") + place + edits)
                    }
                }
            }
        }

        private fun server(probe: ProjectProbe, part: ServerPart): Step {
            val commit = part.commit ?: return Step(StepState.UNKNOWN, "Not updated with PocketDev yet")
            if (probe.state != ProjectProbe.State.OK) return Step(StepState.UNKNOWN, "Not compared")
            val missing = probe.since[commit]?.missing
            return when {
                missing == 0 || commit == probe.upstream -> Step(StepState.CURRENT, "Running ${short(commit)}")
                missing == null -> Step(StepState.PENDING, "Running ${short(commit)}, which the repository no longer has")
                else -> Step(StepState.PENDING, "Running ${short(commit)}, ${if (missing == 1) "1 new commit" else "$missing new commits"}")
            }
        }

        private fun build(probe: ProjectProbe, apkPath: String, evidence: ApkEvidence): Step {
            if (probe.apks.isEmpty()) return Step(StepState.PENDING, "No APK built yet")
            val path = runCatching { ApkArtifactPath.select(apkPath, probe.apks.keys.toList()) }.getOrNull()
                ?: return Step(StepState.UNKNOWN, "Several APKs, none is chosen")
            val sha256 = probe.apks[path] ?: return Step(StepState.PENDING, "The configured APK does not exist")
            val revision = evidence.revisions[sha256] ?: return Step(StepState.UNKNOWN, "The APK was not built with Get APK")
            if (probe.appFolder.isEmpty() && probe.dirty && revision.clean && revision.commit == probe.head) {
                return Step(StepState.UNKNOWN, "Built from ${short(revision.commit)}, the checkout has local edits")
            }
            return revision.compared(probe, "Built from")
        }

        private fun install(probe: ProjectProbe, evidence: ApkEvidence, installed: InstalledApp): Step = when (installed) {
            InstalledApp.NoPackage -> Step(StepState.UNKNOWN, "No APK was downloaded yet")
            InstalledApp.Missing -> Step(StepState.PENDING, "Not found on this phone")
            is InstalledApp.Found -> (evidence.revisions[installed.sha256]?.compared(probe, "Installed from")
                ?: Step(StepState.UNKNOWN, "The installed version has an unknown origin")).copy(by = installed.by)
        }

        private fun Revision.compared(probe: ProjectProbe, prefix: String): Step {
            val changed = probe.since[commit]?.app
            if (probe.appFolder.isEmpty() || changed == null) return comparedAsWhole(probe, prefix)
            val before = editsIn(probe.appFolder)
            return when {
                changed -> Step(StepState.PENDING, "$prefix ${short(commit)}, ${probe.appFolder} has changed since")
                before == null || probe.appEdits == null -> Step(StepState.UNKNOWN, "$prefix ${short(commit)} with local edits")
                before != probe.appEdits -> Step(StepState.PENDING, "$prefix ${short(commit)}, the local edits in ${probe.appFolder} have changed since")
                else -> Step(StepState.CURRENT, "$prefix ${short(commit)}, no changes in ${probe.appFolder} since")
            }
        }

        private fun Revision.comparedAsWhole(probe: ProjectProbe, prefix: String): Step = when {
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

enum class Suggestion { NONE, PULL, PUSH_BRANCH, CHECK_BRANCH, UPDATE_SERVER, GET_APK, INSTALL, CLONE, SET_FOLDER }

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
    /** The first check since the app started, or the one after a command, is not finished yet. */
    val checking: Boolean = false,
    /** Only filled if there are several. Then [steps] belong to the chosen one. */
    val apps: List<AppSteps> = emptyList(),
    /** A local download whose verified bytes match the APK in the latest probe. */
    val localApk: String? = null,
    /** An app that a script builds, which Get APK could call. Whether it already does is up to its settings. */
    val scriptApp: ScriptApp? = null,
    val incomingPullRequests: List<IncomingPullRequest> = emptyList(),
    /** The configured repository, as owner/name. Null if PocketDev could not clone it. */
    val repository: String? = null,
) {
    /** Older values are shown, but never counted as the current state. */
    val status: OverviewStatus get() = if (error != null || steps == null) OverviewStatus.UNKNOWN else steps.status

    /** The most urgent state of all apps in use. */
    val overall: OverviewStatus get() = apps.filter { it.used }.map { of(it).status }.ifEmpty { listOf(status) }.min()

    fun of(app: AppSteps): ProjectOverview = copy(steps = steps?.copy(build = app.build, install = app.install), apps = emptyList(), localApk = app.localApk)

    /** The project as seen by the app with this APK, which may have been chosen after the last check. */
    fun showing(apkPath: String): ProjectOverview {
        val app = apps.firstOrNull { apkPath.isNotBlank() && it.app.module == ApkApps.module(apkPath) } ?: return this
        return of(app).copy(apps = apps)
    }

    /** The one action that would bring the project up to date. Nothing is suggested while the state is unclear. */
    fun suggestion(getApk: Boolean = android): Suggestion {
        val steps = steps.takeIf { error == null } ?: return Suggestion.NONE
        return when {
            steps.folderMissing -> if (repository != null) Suggestion.CLONE else Suggestion.SET_FOLDER
            steps.testsFailed -> Suggestion.NONE
            steps.branch != null -> steps.branch.next
            steps.sync.state != StepState.PENDING && steps.sync.state != StepState.CURRENT -> Suggestion.NONE
            steps.server != null && steps.server.state != StepState.CURRENT -> Suggestion.UPDATE_SERVER
            !getApk -> if (steps.sync.state == StepState.PENDING) Suggestion.PULL else Suggestion.NONE
            steps.build.state != StepState.CURRENT || steps.sync.state == StepState.PENDING && !steps.appFolder -> Suggestion.GET_APK
            steps.sync.state == StepState.PENDING -> Suggestion.PULL
            steps.install.state != StepState.CURRENT -> Suggestion.INSTALL
            else -> Suggestion.NONE
        }
    }

    /**
     * The same after Get APK has finished on this phone. [installed] tells whether the downloaded APK is installed, null if that is unknown.
     * What was just built needs no other build unless the check found something new.
     */
    fun suggestionAfterGetApk(installed: Boolean?): Suggestion {
        if (steps?.testsFailed == true) return Suggestion.NONE
        if (folderMissing) return suggestion()
        val outdated = steps?.sync?.state == StepState.PENDING && !steps.appFolder || steps?.build?.state == StepState.PENDING
        val next = suggestion(getApk = true)
        return when {
            installed == null || outdated -> next
            installed -> next.takeIf { it == Suggestion.UPDATE_SERVER || it == Suggestion.PULL } ?: Suggestion.NONE
            else -> Suggestion.INSTALL
        }
    }

    /** Nothing works in this project before its folder exists. */
    val folderMissing: Boolean get() = error == null && steps?.folderMissing == true

    /** Whether this app needs Get APK or an installation next. */
    val needsApk: Boolean get() = suggestion().let { it == Suggestion.GET_APK || it == Suggestion.INSTALL }

    /** The status as a sentence, for the project itself. */
    val headline: String get() = when (status) {
        OverviewStatus.CURRENT -> if (steps?.server != null) (if (android) "Server and app are up to date" else "The server is up to date") else if (android) "Latest APK is installed" else "No new commits on main"
        OverviewStatus.SYNC -> steps!!.missing.let { if (it == 1) "1 new commit on main" else "$it new commits on main" }
        OverviewStatus.SERVER -> "The server runs an older version"
        OverviewStatus.BUILD -> "Latest APK is not built yet"
        OverviewStatus.INSTALL -> "Latest APK is not installed yet"
        OverviewStatus.BLOCKED -> "Blocked"
        OverviewStatus.BRANCH -> when (steps?.branch?.next) {
            Suggestion.PULL -> "The branch is already in main"
            Suggestion.PUSH_BRANCH -> "The branch is not pushed yet"
            else -> "The branch is not merged yet"
        }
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
