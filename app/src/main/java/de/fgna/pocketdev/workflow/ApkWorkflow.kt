package de.fgna.pocketdev.workflow

import de.fgna.pocketdev.project.ApkApps

enum class ApkStage(val label: String) {
    CHECK("Check changes"),
    TEST("Tests"),
    BUILD("Build"),
    RETRIEVE("Retrieve APK"),
    /** Only in a run of its own, see [ApkWorkflow.serverUpdate]. */
    UPDATE("Run update"),
}

enum class StageStatus { PENDING, RUNNING, PASSED, REUSED, SKIPPED, FAILED, CANCELLED }

data class StageState(
    val stage: ApkStage,
    val status: StageStatus = StageStatus.PENDING,
    /** Why the stage has this status, for example why an earlier result was or was not reused. */
    val note: String = "",
    val output: String = "",
    /** Tells several tests apart. */
    val test: String = "",
    val label: String = stage.label,
)

data class ApkWorkflow(val stages: List<StageState> = (ApkStage.entries - ApkStage.UPDATE).map(::StageState), val recovered: Boolean = false) {
    /** Only a verified download completes the last stage. */
    val ready: Boolean get() = stages.last().let { it.stage == ApkStage.RETRIEVE && it.status == StageStatus.PASSED }
    /** A run of only the tests, or of a server update, ends without an APK. */
    val testsOnly: Boolean get() = stages.none { it.stage == ApkStage.RETRIEVE }
    val running: Boolean get() = stages.any { it.status == StageStatus.RUNNING }

    fun with(stage: ApkStage, status: StageStatus, note: String = "", output: String = "", test: String = ""): ApkWorkflow =
        copy(stages = stages.map { if (it.stage == stage && it.test == test) it.copy(status = status, note = note, output = output) else it })

    companion object {
        fun serverUpdate() = ApkWorkflow(listOf(StageState(ApkStage.CHECK), StageState(ApkStage.UPDATE)))

        /** One line per test. A single one is just called Tests, like the stage. */
        fun of(tests: Map<String, String>, buildApk: Boolean) = ApkWorkflow((ApkStage.entries - ApkStage.UPDATE).filter { buildApk || it <= ApkStage.TEST }.flatMap { stage ->
            if (stage != ApkStage.TEST || tests.isEmpty() || tests.keys == setOf(TestCatalog.PROJECT)) listOf(StageState(stage))
            else tests.map { (id, name) -> StageState(stage, test = id, label = name) }
        })
    }
}

/** What a build or test run started from. [unknown] tells why an equal fingerprint would prove nothing. */
data class Fingerprint(val sources: String?, val surroundings: String?, val unknown: String?, val revision: Revision? = null)

/** The commit that something was built from. [clean] means without local edits, otherwise [edits] identifies them if it could be found out. */
data class Revision(val commit: String, val clean: Boolean, val edits: String? = null, val appFolder: String = "", val appEdits: String? = null) {
    /** Identifies the local edits inside the app folder, null if they are unknown. */
    fun editsIn(folder: String): String? = if (clean) NO_EDITS else appEdits.takeIf { appFolder == folder }

    companion object {
        const val NO_EDITS = "none"
    }
}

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

/** Results of tests and builds. [apks] maps each APK in the project to its SHA-256 right after the build. */
data class ApkEvidence(
    /** By the id of the test. */
    val tests: Map<String, StageEvidence> = emptyMap(),
    val build: StageEvidence? = null,
    val apks: Map<String, String> = emptyMap(),
    /** Which commit an APK was built from, by its SHA-256. Unlike a reusable result, this stays true. */
    val revisions: Map<String, Revision> = emptyMap(),
    /** The package name in the latest downloaded APK of each app, by its module. "" stands for the only app. */
    val packages: Map<String, String> = emptyMap(),
    /** The checkout whose tests most recently failed. A passed test clears this. */
    val failedTests: Revision? = null,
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
