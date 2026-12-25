package de.fgna.pocketdev.workflow

import de.fgna.pocketdev.project.ApkApps

enum class ApkStage(val label: String) {
    CHECK("Check changes"),
    TEST("Tests"),
    BUILD("Build"),
    RETRIEVE("Retrieve APK"),
}

enum class StageStatus { PENDING, RUNNING, PASSED, REUSED, SKIPPED, FAILED, CANCELLED }

data class StageState(
    val stage: ApkStage,
    val status: StageStatus = StageStatus.PENDING,
    /** Why the stage has this status, for example why an earlier result was or was not reused. */
    val note: String = "",
    val output: String = "",
)

data class ApkWorkflow(val stages: List<StageState> = ApkStage.entries.map(::StageState)) {
    /** Only a verified download completes the last stage. */
    val ready: Boolean get() = stages.last().status == StageStatus.PASSED
    val running: Boolean get() = stages.any { it.status == StageStatus.RUNNING }

    fun with(stage: ApkStage, status: StageStatus, note: String = "", output: String = ""): ApkWorkflow =
        copy(stages = stages.map { if (it.stage == stage) StageState(stage, status, note, output) else it })
}

/** What a build or test run started from. [unknown] tells why an equal fingerprint would prove nothing. */
data class Fingerprint(val sources: String?, val surroundings: String?, val unknown: String?, val revision: Revision? = null)

/** The commit that something was built from. [clean] means without local edits. */
data class Revision(val commit: String, val clean: Boolean)

data class StageEvidence(val command: String, val sources: String, val surroundings: String) {
    /** Null if the earlier result still counts, otherwise the reason to run again. */
    fun outdated(command: String, now: Fingerprint): String? = when {
        now.unknown != null -> now.unknown
        command != this.command -> "The command changed"
        now.sources != sources -> "Sources changed"
        now.surroundings != surroundings -> "Local configuration or tools changed"
        else -> null
    }
}

/** Results of successful runs. [apks] maps each APK in the project to its SHA-256 right after the build. */
data class ApkEvidence(
    val test: StageEvidence? = null,
    val build: StageEvidence? = null,
    val apks: Map<String, String> = emptyMap(),
    /** Which commit an APK was built from, by its SHA-256. Unlike a reusable result, this stays true. */
    val revisions: Map<String, Revision> = emptyMap(),
    /** The package name in the latest downloaded APK of each app, by its module. "" stands for the only app. */
    val packages: Map<String, String> = emptyMap(),
) {
    /** The package behind an APK path. Without a path, the project has to have only one app. */
    fun packageOf(path: String): String? = if (path.isBlank()) packages.values.singleOrNull() else packages[ApkApps.module(path)]

    fun withPackage(path: String, name: String): ApkEvidence = copy(packages = packages - "" + (ApkApps.module(path) to name))

    fun withRevision(apks: Collection<String>, revision: Revision): ApkEvidence {
        val added = apks.associateWith { revision }
        return copy(revisions = ((revisions - added.keys).entries.map { it.toPair() } + added.toList()).takeLast(MAX_REVISIONS).toMap())
    }

    private companion object {
        const val MAX_REVISIONS = 40
    }
}
