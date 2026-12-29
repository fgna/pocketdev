package de.fgna.pocketdev.ssh

import de.fgna.pocketdev.project.ProjectCommandBuilder
import java.util.UUID
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs a command that keeps going on the server when the connection drops, and attaches to it again.
 *
 * The command runs in its own session and writes to files in a private folder. The SSH connection only follows them.
 * Every connection sends the same script, and creating the folder decides who starts the command, so it never runs twice.
 */
internal class DetachedCommand(
    private val commandId: String,
    private val patienceMs: Long = 30 * 60_000L,
    private val retryDelaysMs: List<Long> = listOf(2_000L, 5_000L, 10_000L, 15_000L, 30_000L),
    private val jobId: String = UUID.randomUUID().toString(),
    private val resumeOnly: Boolean = false,
    private val answered: Int = 0,
    private val onAnswered: (Int) -> Unit = {},
    /** Runs a script over a new connection. Without an ID it is a short request that Stop does not reach. */
    private val connect: (script: String, commandId: String?) -> Flow<CommandEvent>,
) {
    init { require(runCatching { UUID.fromString(jobId).toString() == jobId }.getOrDefault(false)) }

    fun execute(command: String, loginShell: Boolean, fish: Boolean = false): Flow<CommandEvent> = flow {
        val script = RemoteShellCommand.build(command, loginShell, interactiveSudo = true, fish)
        val stop = SshjCommandExecutor.holdDetached(commandId)
        try {
            var started = false
            var answeredPrompts = answered
            var lostAt = 0L
            var losses = 0
            while (true) {
                var end: CommandEvent = CommandEvent.ConnectionFailed("The connection ended")
                var connectedAt: Long? = null
                connect(followScript(script, answeredPrompts, again = started || resumeOnly), commandId).collect { event ->
                    when (event) {
                        CommandEvent.Connecting -> if (!started) emit(event)
                        CommandEvent.Connected -> {
                            // Stop may have arrived between two connections.
                            if (stop.isCompleted) thread(name = "pocketdev-stop", isDaemon = true) { SshjCommandExecutor.cancelMatching(commandId) }
                            if (started) emit(CommandEvent.Resumed)
                            started = true
                            connectedAt = now()
                            emit(event)
                        }
                        is CommandEvent.SudoPasswordSubmitted -> {
                            answeredPrompts++
                            onAnswered(answeredPrompts)
                            emit(event)
                        }
                        is CommandEvent.Completed, is CommandEvent.ConnectionFailed, is CommandEvent.HostKeyTrustRequired -> end = event
                        else -> emit(event)
                    }
                }
                val result = end
                // Without an exit status the server closed the connection before the command was over.
                val lost = result is CommandEvent.ConnectionFailed && result.kind == SshFailureKind.UNREACHABLE ||
                    result is CommandEvent.Completed && result.exitCode == -1
                if (!started || !lost && (result !is CommandEvent.Completed || result.confirmed)) {
                    emit(if (started && result is CommandEvent.ConnectionFailed) result.copy(message = "${result.message} $MAY_RUN") else result)
                    return@flow
                }
                if (!lost || stop.isCompleted) {
                    emit(stopOnServer())
                    return@flow
                }
                // A connection that keeps breaking does not start the patience again.
                if (losses == 0 || connectedAt?.let { now() - it >= STABLE_MS } == true) {
                    lostAt = now()
                    losses = 0
                }
                if (now() - lostAt > patienceMs) {
                    emit(CommandEvent.ConnectionFailed("The connection was lost and could not be restored. $MAY_RUN"))
                    return@flow
                }
                if (connectedAt != null) {
                    emit(CommandEvent.Output(OutputStreamKind.STDERR, "\n[PocketDev] Connection lost. The command keeps running on the server. Reconnecting…\n"))
                }
                withTimeoutOrNull(retryDelaysMs[losses.coerceAtMost(retryDelaysMs.lastIndex)]) { stop.await() }
                losses++
                if (stop.isCompleted) {
                    emit(stopOnServer())
                    return@flow
                }
            }
        } finally {
            SshjCommandExecutor.releaseDetached(commandId, stop)
        }
    }

    private suspend fun stopOnServer(): CommandEvent {
        repeat(STOP_ATTEMPTS) { attempt ->
            if (attempt > 0) delay(1_000)
            var stopped = false
            connect(stopScript(), null).collect { if (it is CommandEvent.Completed) stopped = it.exitCode == 0 }
            if (stopped) return CommandEvent.Completed(130)
        }
        return CommandEvent.ConnectionFailed("Stop did not reach the server. $MAY_RUN")
    }

    private fun now() = System.nanoTime() / 1_000_000

    private fun followScript(command: String, answeredPrompts: Int, again: Boolean) =
        sh(FOLLOW, jobId, answeredPrompts.toString(), if (again) "again" else "first", command)

    private fun stopScript() = sh(STOP, jobId)

    /** The user's shell may be anything, so only quoting is left to it. */
    private fun sh(script: String, vararg arguments: String) = RemoteShellCommand.posix(script, "pocketdev", *arguments)

    companion object {
        /** An interrupted job is gone, and nothing was started in its place. */
        const val UNAVAILABLE = "unavailable or expired. No command was started."

        /** The command did start, but something ended it, such as the server when its memory was full. */
        const val NO_RESULT = "the command ended on the server without a result."

        private const val MAY_RUN = "The command may still be running on the server."
        private const val STABLE_MS = 60_000L
        private const val STOP_ATTEMPTS = 3
        private const val REPLAY_BYTES = 64 * 1024

        private fun shell(template: String) = template.trimIndent().replace("@", "$")

        private val COMMON = shell(
            """
            jobs="@{XDG_CACHE_HOME:-@HOME/.cache}/pocketdev/jobs"
            dir="@jobs/@1"
            mask="@(umask)"
            umask 077
            alive() { [ ! -e "@dir/exit" ] && kill -0 "@pid" 2>/dev/null; }
            # The process may be gone and its number taken by another one. Not every ps knows these options.
            owner() {
              case "@({ ps -p "@pid" -o args= || tr '\000' ' ' < "/proc/@pid/cmdline"; } 2>/dev/null)" in
                *"@dir"*) echo mine ;;
                '') echo unknown ;;
                *) echo other ;;
              esac
            }
            # Only what is certainly the job of this command gets a signal.
            group() { [ "@(owner)" = mine ] && kill -s "@1" -- "-@pid" 2>/dev/null; }
            pause=0.3
            sleep 0.1 2>/dev/null || pause=1
            """,
        )

        /** Leader of the new session. It outlives Stop just long enough to record how the command ended. */
        private val JOB = shell(
            """
            stopped=
            trap 'stopped=1' INT TERM
            trap : HUP
            echo "@@" > "@1/pid"
            "@2" -c "@3" 0<>"@1/in" > "@1/out" 2> "@1/err"
            code="@?"
            # Stop also ends what the command left in the background.
            if [ -n "@stopped" ]; then
              kill -s TERM -- "-@@"
              tries=0
              while [ "@tries" -lt 5 ] && ps -A -o pid= -o pgid= -o stat= | { found=1
                while read -r p g state; do [ "@g" != "@@" ] || [ "@p" = "@@" ] || case "@state" in Z*) ;; *) found=0 ;; esac; done
                exit "@found"; }; do sleep 0.1 2>/dev/null || sleep 1; tries=@((tries + 1)); done
            fi
            echo "@code" > "@1/exit.new"
            mv "@1/exit.new" "@1/exit"
            [ -z "@stopped" ] || kill -s KILL -- "-@@"
            """,
        )

        private val REAP = "sleep 1; [ -e \"\$1/exit\" ] || { kill -s KILL -- \"-\$2\"; echo 137 > \"\$1/exit\"; }"

        private val FOLLOW = COMMON + "\n" + shell(
            """
            answered="@2" again="@3" command="@4" shell="@{SHELL:-/bin/sh}"
            case "@shell" in */fish) shell=bash ;; esac
            quiet() { "__ALL__" 3<&- 4<&- </dev/null >/dev/null 2>&1; }
            if [ "@again" = again ] && { [ ! -s "@dir/pid" ] || [ ! -f "@dir/out" ] || [ ! -f "@dir/err" ] || [ -e "@dir/direct" ]; }; then
              echo 'PocketDev cannot attach to this command again. Its result is unknown. The job is $UNAVAILABLE' >&2
              exit 1
            fi
            if [ "@again" = first ] && mkdir -p "@jobs" 2>/dev/null && mkdir "@dir" 2>/dev/null; then
              find "@jobs" -mindepth 2 -maxdepth 2 -name exit -mmin +60 2>/dev/null | while IFS= read -r old; do rm -rf "@{old%/exit}"; done
              if setsid -f true 2>/dev/null && mkfifo "@dir/in"; then
                : > "@dir/out"; : > "@dir/err"
                (umask "@mask"; quiet setsid -f sh -c __JOB__ pocketdev-job "@dir" "@shell" "@command")
              else
                : > "@dir/direct"
              fi
            fi
            if [ "@again" = first ] && { [ ! -d "@dir" ] || [ -e "@dir/direct" ]; }; then
              umask "@mask"
              exec "@shell" -c "@command"
            fi
            tries=0
            until [ -s "@dir/pid" ]; do
              tries=@((tries + 1))
              if [ -e "@dir/direct" ] || [ "@tries" -gt 20 ]; then
                echo 'PocketDev cannot attach to this command again. Its result is unknown.' >&2
                exit 1
              fi
              sleep "@pause"
            done
            pid="@(cat "@dir/pid")"
            trap 'group INT' INT
            trap 'group TERM && quiet setsid -f sh -c __REAP__ pocketdev-reap "@dir" "@pid"' TERM
            input=
            mine=
            # Reading along is harmless, so there it is enough that the process is not known to be another one.
            if alive && [ "@(owner)" != other ]; then
              mine=1
              exec 4<&0
              cat <&4 2>/dev/null > "@dir/in" &
              input="@!"
              exec 4<&-
            fi
            size() { echo "@((@(wc -c < "@1")))"; }
            out=0 err=0
            if [ "@again" = again ]; then
              out="@(size "@dir/out")" err="@(size "@dir/err")"
              head -c "@out" "@dir/out" | tail -c $REPLAY_BYTES
              head -c "@err" "@dir/err" | tail -c $REPLAY_BYTES | sed 's/${SudoPromptParser.MARKER}//g' >&2
              asked="@(head -c "@err" "@dir/err" | grep -ao '${SudoPromptParser.MARKER}' | wc -l)"
              [ "@asked" -le "@answered" ] || printf '%s' '${SudoPromptParser.MARKER}' >&2
            fi
            while :; do
              over=
              # Whose process it is was checked above. This runs all the time, so it must stay cheap.
              if [ -z "@mine" ] || ! alive; then over=1; fi
              next="@(size "@dir/out")"
              [ "@next" -le "@out" ] || tail -c "+@((out + 1))" "@dir/out" | head -c "@((next - out))"
              out="@next"
              next="@(size "@dir/err")"
              [ "@next" -le "@err" ] || tail -c "+@((err + 1))" "@dir/err" | head -c "@((next - err))" >&2
              err="@next"
              [ -z "@over" ] || break
              sleep "@pause"
            done
            [ -z "@input" ] || kill "@input" 2>/dev/null
            if [ ! -e "@dir/exit" ]; then
              echo 'PocketDev: $NO_RESULT' >&2
              exit 137
            fi
            exit "@(cat "@dir/exit")"
            """,
        ).replace("__JOB__", ProjectCommandBuilder.shellQuote(JOB)).replace("__ALL__", "\$@")
            // Inside the single quotes of the trap.
            .replace("__REAP__", "\"" + REAP.replace("\"", "\\\"").replace("$", "\\$") + "\"")

        private val STOP = COMMON + "\n" + shell(
            """
            # Whoever creates the folder decides: a start that is still on its way finds it and does nothing.
            if mkdir -p "@jobs" && mkdir "@dir" 2>/dev/null; then echo 130 > "@dir/exit"; exit 0; fi
            [ ! -e "@dir/direct" ] || exit 1
            tries=0
            until [ -s "@dir/pid" ] || [ -e "@dir/exit" ]; do
              tries=@((tries + 1))
              [ "@tries" -le 10 ] || exit 1
              sleep "@pause"
            done
            [ ! -e "@dir/exit" ] || exit 0
            pid="@(cat "@dir/pid")"
            for signal in INT TERM; do
              alive || exit 0
              case "@(owner)" in
                other) exit 0 ;;
                unknown) exit 1 ;; # Nothing was stopped, and PocketDev must not say so.
              esac
              group "@signal"
              tries=0
              while [ "@tries" -lt 5 ] && [ ! -e "@dir/exit" ]; do sleep "@pause"; tries=@((tries + 1)); done
            done
            alive || exit 0
            group KILL && echo 137 > "@dir/exit"
            """,
        )
    }
}
