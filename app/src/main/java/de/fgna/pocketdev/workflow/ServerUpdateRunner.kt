package de.fgna.pocketdev.workflow

import kotlin.coroutines.cancellation.CancellationException

/** Updates the checkout like Get APK and then runs the command that updates the server part of a project. */
class ServerUpdateRunner(
    private val projectPath: String,
    private val command: String,
    private val host: ApkWorkflowHost,
    /** Gets the commit that runs now. Only called after a success. */
    private val onUpdated: (String) -> Unit,
) {
    private var workflow = ApkWorkflow.serverUpdate()
    private var stage = ApkStage.CHECK

    companion object {
        /** A repository can bring its own command. */
        const val SCRIPT = ".pocketdev/server-update.sh"
        const val SCRIPT_COMMAND = "bash $SCRIPT"
        /** Restarts the server part as it is. It is only run on request. */
        const val RESTART = ".pocketdev/server-restart.sh"
        const val RESTART_COMMAND = "bash $RESTART"
    }

    suspend fun run() {
        try {
            set(StageStatus.RUNNING)
            val note = ApkWorkflowScripts.note(host.check(ApkWorkflowScripts.update(projectPath)).output)
            val commit = head()
            set(StageStatus.PASSED, note)
            stage = ApkStage.UPDATE
            set(StageStatus.RUNNING)
            val result = host.execute(command, "", command).orEnd()
            // Another tab or program may have changed the checkout meanwhile. Then nobody knows what runs.
            val known = commit.isNotEmpty() && commit == head()
            if (known) onUpdated(commit)
            set(StageStatus.PASSED, if (known) "" else "The commit changed while this ran, so the running version is unknown", result.output)
        } catch (end: StageEnd) {
            set(end.status, end.message.orEmpty(), end.output)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            set(StageStatus.FAILED, error.message ?: error::class.java.simpleName)
        }
    }

    private suspend fun head() = host.check(ApkWorkflowScripts.head(projectPath)).output.trim()

    private fun set(status: StageStatus, note: String = "", output: String = "") {
        workflow = workflow.with(stage, status, note, output)
        host.report(workflow)
    }
}
