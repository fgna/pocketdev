package de.fgna.pocketdev.localmodel

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import org.json.JSONArray
import org.json.JSONObject

/** A model file on this phone. The file stays where it is; PocketDev only remembers it. */
data class LocalModelProfile(
    val id: String,
    val name: String,
    val uri: String,
    val fileName: String,
    val sizeBytes: Long,
    /** Architecture, size and quantization as reported by the runtime when the model was loaded. */
    val description: String = "",
)

data class LocalModelCollection(val models: List<LocalModelProfile> = emptyList(), val selectedId: String? = null) {
    val selected: LocalModelProfile? get() = models.firstOrNull { it.id == selectedId } ?: models.firstOrNull()

    fun with(model: LocalModelProfile): LocalModelCollection =
        if (models.any { it.id == model.id }) copy(models = models.map { if (it.id == model.id) model else it })
        else LocalModelCollection(models + model, model.id)

    fun without(id: String): LocalModelCollection = LocalModelCollection(models.filterNot { it.id == id }, selectedId.takeIf { it != id })
}

class LocalModelRepository(context: Context) {
    private val prefs = context.getSharedPreferences("pocketdev-local-models", Context.MODE_PRIVATE)

    fun load(): LocalModelCollection = runCatching {
        val saved = JSONObject(prefs.getString(KEY, null) ?: return LocalModelCollection())
        val models = saved.getJSONArray("models")
        LocalModelCollection(
            (0 until models.length()).map(models::getJSONObject).map {
                LocalModelProfile(it.getString("id"), it.getString("name"), it.getString("uri"), it.getString("file"), it.getLong("size"), it.getString("description"))
            },
            saved.optString("selected").ifEmpty { null },
        )
    }.getOrDefault(LocalModelCollection())

    fun save(collection: LocalModelCollection) {
        val models = collection.models.map {
            JSONObject().put("id", it.id).put("name", it.name).put("uri", it.uri).put("file", it.fileName).put("size", it.sizeBytes).put("description", it.description)
        }
        prefs.edit().putString(KEY, JSONObject().put("models", JSONArray(models)).put("selected", collection.selectedId.orEmpty()).toString()).apply()
    }

    private companion object {
        const val KEY = "models.v1"
    }
}

/** Access to model files through the system's file picker. Call from a background thread. */
internal class ModelFiles(context: Context) {
    private val resolver = context.contentResolver

    /** Checks the chosen file and keeps the permission to read it. */
    fun inspect(uri: Uri): LocalModelProfile {
        val (name, size) = open(uri.toString()).use { file ->
            val header = ByteArray(4)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(file.dup()).use { check(it.read(header) == 4 && String(header, Charsets.ISO_8859_1) == "GGUF") { "This is not a model in GGUF format." } }
            val name = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull() ?: uri.lastPathSegment.orEmpty()
            name to file.statSize
        }
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            .onFailure { error("Android gives no lasting access to this file. Choose it from the phone's storage.") }
        return LocalModelProfile("", name.substringBeforeLast('.').take(60), uri.toString(), name, size)
    }

    fun open(uri: String): android.os.ParcelFileDescriptor {
        val file = try {
            resolver.openFileDescriptor(Uri.parse(uri), "r")
        } catch (_: FileNotFoundException) {
            null
        } catch (_: SecurityException) {
            null
        }
        checkNotNull(file) { "The file is no longer available. Edit the model and choose the file again." }
        // A cloud provider may stream the file instead of storing it here.
        if (file.statSize <= 0) { file.close(); error("The file is not stored on this phone. Download it first.") }
        return file
    }

    fun release(uri: String) {
        runCatching { resolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }
}
