package de.fgna.pocketdev.nightshift

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import de.fgna.pocketdev.InteractiveMainActivity
import de.fgna.pocketdev.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Tells when a run has ended. Android looks at the board from time to time, but only as long as a run is active or can
 * start by itself. Android decides when exactly, so it may be late.
 */
internal object NightshiftWatch {
    const val JOB = 1301
    const val NOTIFICATION = 1302
    const val CAPACITY = 1303
    const val EXTRA_QUEUE = "nightshift-queue"
    const val EXTRA_OPEN = "nightshift"
    private const val CHANNEL = "pocketdev_nightshift"
    /** The shortest interval that Android allows. */
    private const val INTERVAL_MS = 15 * 60_000L
    /** After about a day without an answer it is given up until the page is opened again. */
    private const val MAXIMUM_MISSES = 96
    private const val KEY_ACTIVE = "watch-active"
    private const val KEY_MISSES = "watch-misses"
    const val KEY_NOTIFY = "notify"
    const val KEY_ENABLED = "enabled"
    const val KEY_SERVER = "server"

    fun preferences(context: Context) = context.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE)!!

    fun wanted(context: Context) = preferences(context).let { it.getBoolean(KEY_ENABLED, false) && it.getBoolean(KEY_NOTIFY, true) }

    /** Takes every answer of the board, whoever asked. [onScreen]: the owner sees it anyway. */
    @Synchronized fun seen(context: Context, board: NightshiftBoard, onScreen: Boolean) {
        val before = preferences(context).getBoolean(KEY_ACTIVE, false)
        preferences(context).edit { putBoolean(KEY_ACTIVE, board.active); remove(KEY_MISSES) }
        if (!wanted(context)) return stop(context)
        if (before && !board.active && !onScreen) notify(context, board)
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!board.needsWork || onScreen) manager.cancel(CAPACITY)
        else if (manager.areNotificationsEnabled()) {
            val key = "capacity-" + board.spare.prompt
            if (preferences(context).getLong(key, 0) != board.spare.atMs) {
                notify(context, board, capacity = true)
                preferences(context).edit { putLong(key, board.spare.atMs) }
            }
        }
        if (board.active || board.nightly.isNotEmpty() || board.spare.on) start(context) else stop(context)
    }

    @Synchronized fun missed(context: Context) {
        val misses = preferences(context).getInt(KEY_MISSES, 0) + 1
        preferences(context).edit { putInt(KEY_MISSES, misses) }
        if (misses >= MAXIMUM_MISSES) stop(context)
    }

    /** Another server, or not wanted any more. */
    @Synchronized fun forget(context: Context) {
        preferences(context).edit { remove(KEY_ACTIVE); remove(KEY_MISSES); remove("capacity-codex"); remove("capacity-claude") }
        dismiss(context)
        stop(context)
    }

    fun dismiss(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(NOTIFICATION)
        manager.cancel(CAPACITY)
    }

    private fun start(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        // Scheduling it again would start the interval anew each time.
        if (scheduler.getPendingJob(JOB) != null) return
        scheduler.schedule(
            JobInfo.Builder(JOB, ComponentName(context, NightshiftWatchService::class.java))
                .setPeriodic(INTERVAL_MS).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build(),
        )
    }

    private fun stop(context: Context) = context.getSystemService(JobScheduler::class.java).cancel(JOB)

    private fun notify(context: Context, board: NightshiftBoard, capacity: Boolean = false) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Nightshift", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, InteractiveMainActivity::class.java).putExtra(EXTRA_OPEN, true)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val id = if (capacity) CAPACITY else NOTIFICATION
        if (capacity) open.putExtra(EXTRA_QUEUE, true)
        val text = if (capacity) board.spare.note.replace("{at}", android.text.format.DateUtils.formatDateTime(
            context, board.spare.atMs, android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or android.text.format.DateUtils.FORMAT_SHOW_TIME,
        )) else board.endInWords
        manager.notify(
            id,
            Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(if (capacity) board.queueAction else "Nightshift has finished").setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
                .apply { if (capacity) setTimeoutAfter((board.spare.atMs - System.currentTimeMillis()).coerceAtLeast(1L)) }
                .setAutoCancel(true).build(),
        )
    }
}

/** What matters after a run. */
internal val NightshiftBoard.endInWords: String
    get() {
        val waiting = count(Column.STOPPED)
        return listOfNotNull(
            loggedOut?.let { "${it.label} has to log in again on the server" } ?: whyEnded?.trimEnd('.'),
            when (waiting) { 0 -> null; 1 -> "1 item needs you"; else -> "$waiting items need you" },
            "Last 24 h: $mergedToday merged, $stoppedToday stopped",
        ).joinToString(" · ")
    }

/** One look at the board. A failed one says nothing, the next one comes by itself. */
class NightshiftWatchService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onStartJob(params: JobParameters): Boolean {
        if (!NightshiftWatch.wanted(this)) {
            NightshiftWatch.forget(this)
            return false
        }
        val server = NightshiftWatch.preferences(this).getString(NightshiftWatch.KEY_SERVER, null)
        scope.launch {
            try {
                val board = NightshiftConnection(application).board(server, fresh = true)
                // Another server may have been chosen meanwhile.
                if (server == NightshiftWatch.preferences(application).getString(NightshiftWatch.KEY_SERVER, null)) {
                    NightshiftWatch.seen(application, board, NightshiftScreenState.visible)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                NightshiftWatch.missed(application)
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/** Whether the owner looks at the page right now. */
internal object NightshiftScreenState {
    @Volatile var visible = false
}
