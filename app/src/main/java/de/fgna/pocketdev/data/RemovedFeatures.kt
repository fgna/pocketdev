package de.fgna.pocketdev.data

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract

/** Deletes what agents and local models left on the phone. Both were part of a few builds and then removed. */
internal object RemovedFeatures {
    fun clean(context: Context) {
        listOf("pocketdev-agents", "pocketdev-local-models").forEach(context::deleteSharedPreferences)
        // Only models used access to single files. Files uses folders.
        context.contentResolver.persistedUriPermissions.filterNot { DocumentsContract.isTreeUri(it.uri) }.forEach {
            runCatching { context.contentResolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }
}
