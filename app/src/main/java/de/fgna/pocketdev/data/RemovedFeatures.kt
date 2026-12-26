package de.fgna.pocketdev.data

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract

/** Deletes what agents, local models and the SSH tunnel left on the phone. All were part of earlier builds and then removed. */
internal object RemovedFeatures {
    fun clean(context: Context) {
        listOf("pocketdev-agents", "pocketdev-local-models").forEach(context::deleteSharedPreferences)
        context.getSystemService(NotificationManager::class.java)?.deleteNotificationChannel("pocketdev_local_forward")
        // Only models used access to single files. Files uses folders.
        context.contentResolver.persistedUriPermissions.filterNot { DocumentsContract.isTreeUri(it.uri) }.forEach {
            runCatching { context.contentResolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }
}
