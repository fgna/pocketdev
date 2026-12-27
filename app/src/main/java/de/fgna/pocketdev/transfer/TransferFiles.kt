package de.fgna.pocketdev.transfer

import android.content.ClipData
import android.content.Intent
import android.net.Uri

/** Only provider-backed files; text and network links are not file transfers. */
internal fun ClipData?.fileUris(): List<Uri> = this?.let { clip ->
    (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri?.takeIf { uri -> uri.scheme == "content" } }.distinct()
}.orEmpty()

@Suppress("DEPRECATION")
internal fun Intent.sharedFileUris(): List<Uri> {
    val streams = when (action) {
        Intent.ACTION_SEND -> listOfNotNull(getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> return emptyList()
    }
    return (streams + clipData.fileUris()).filter { it.scheme == "content" }.distinct()
}

internal fun transferName(name: String): String {
    require(name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\\' !in name && '\u0000' !in name) {
        "Unsafe transfer filename: $name"
    }
    return name
}

/** Keep both copies. Callers also reject directory conflicts rather than replacing folders. */
internal fun availableTransferName(rawName: String, exists: (String) -> Boolean): String {
    val name = transferName(rawName)
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    var candidate = name
    var index = 1
    while (exists(candidate)) {
        candidate = "${name.take(dot)} (${index++})${name.drop(dot)}"
    }
    return candidate
}
