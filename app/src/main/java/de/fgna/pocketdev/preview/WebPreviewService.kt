package de.fgna.pocketdev.preview

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import de.fgna.pocketdev.InteractiveMainActivity
import de.fgna.pocketdev.R
import de.fgna.pocketdev.ssh.SshProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Owns one preview across Activity/browser switches. No profile, credential or URL in an Intent. */
class WebPreviewService : Service() {
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Web preview", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stopPreview()
            return START_NOT_STICKY
        }
        val request = synchronized(lock) { active } ?: run { stopSelf(); return START_NOT_STICKY }
        val open = PendingIntent.getActivity(this, 0, Intent(this, InteractiveMainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, WebPreviewService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle("PocketDev · Web preview")
            .setContentText(request.projectName).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_media_pause, "Stop preview", stop).build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(1203, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(1203, notification)
            }
        } catch (_: RuntimeException) {
            stopPreview("Android could not protect Web preview in the background. Start it again from Workspace.")
            return START_NOT_STICKY
        }
        synchronized(lock) {
            if (!request.started) {
                request.started = true
                Thread({
                    request.session.run(request.profile, request.takeSecret(), request.target)
                    handler.post { if (synchronized(lock) { active === request }) stopSelf() }
                }, "web-preview-session").start()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) { stopPreview() }
    override fun onTimeout(startId: Int, fgsType: Int) { stopPreview("Android ended the Web preview background session. Start it again.") }
    override fun onDestroy() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        val request = synchronized(lock) { active }
        // Network shutdown may block briefly; never block Android's main thread.
        Thread {
            request?.session?.close()
            request?.takeSecret()
            synchronized(lock) { if (active === request) active = null }
        }.start()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    private fun stopPreview(error: String? = null) {
        val request = synchronized(lock) { active }
        Thread {
            if (error == null) request?.session?.close() else request?.session?.fail(error)
            handler.post { stopSelf() }
        }.start()
    }

    companion object {
        private const val CHANNEL = "pocketdev_web_preview"
        private const val STOP = "de.fgna.pocketdev.STOP_WEB_PREVIEW"
        private val lock = Any()
        private val mutableState = MutableStateFlow(WebPreviewState())
        val state = mutableState.asStateFlow()
        private var active: Request? = null

        private class Request(
            val projectId: String, val projectName: String, val profile: SshProfile,
            private var secret: String, val target: WebPreviewTarget, val session: WebPreviewSession,
        ) {
            var started = false
            @Synchronized fun takeSecret(): String = secret.also { secret = "" }
        }

        internal fun start(context: Context, projectId: String, projectName: String, profile: SshProfile, secret: String, target: WebPreviewTarget) {
            synchronized(lock) {
                if (active != null || state.value.busy) return
                val session = WebPreviewSession { value ->
                    mutableState.value = value.copy(projectId = projectId, projectName = projectName, serverId = profile.id)
                }
                active = Request(projectId, projectName, profile, secret, target, session)
                mutableState.value = WebPreviewState(PreviewPhase.STARTING, projectId, projectName, profile.id)
            }
            try {
                context.startForegroundService(Intent(context, WebPreviewService::class.java))
            } catch (_: RuntimeException) {
                val request = synchronized(lock) { active }
                request?.takeSecret()
                // No network work has started when Android refuses service creation.
                request?.session?.fail("Android could not start Web preview. Try again from Workspace.")
                synchronized(lock) { if (active === request) active = null }
            }
        }

        fun stop() {
            val request = synchronized(lock) { active }
            Thread { request?.session?.close() }.start()
        }
    }
}
