package de.fgna.pocketdev.artifact

data class ArtifactDownloadState(
    val downloading: Boolean = false,
    val remotePath: String? = null,
    val localPath: String? = null,
    val sizeBytes: Long? = null,
    val sha256: String? = null,
    val verified: Boolean = false,
    val error: String? = ArtifactDownloadHistory.warningFor(localPath),
) {
    /** [error] also carries the harmless message that nothing changed since the last download. */
    val problem: String? get() = error?.takeIf { it != ArtifactDownloadHistory.UNCHANGED }
}
