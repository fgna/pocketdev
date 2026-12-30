package de.fgna.pocketdev.workflow

import java.security.MessageDigest
import java.util.UUID

/** Only command/input hashes and the identity needed to attach to one owned stage. No output or stdin. */
data class ApkCheckpoint(
    val jobId: String,
    val stage: ApkStage,
    val test: String,
    val commandHash: String,
    val sources: String?,
    val surroundings: String?,
    val inputsKnown: Boolean,
    val beforeApks: Map<String, String> = emptyMap(),
    val answeredPrompts: Int = 0,
    val beforeWritten: Map<String, String> = emptyMap(),
) {
    init {
        require(UUID.fromString(jobId).toString() == jobId)
        require(stage == ApkStage.TEST || stage == ApkStage.BUILD)
        require(answeredPrompts >= 0)
    }

    fun matches(inputs: Fingerprint) = inputsKnown && inputs.unknown == null &&
        sources != null && surroundings != null && sources == inputs.sources && surroundings == inputs.surroundings
}

/** Length-prefixed fields distinguish inputs containing newlines without retaining their text. */
internal fun apkIdentity(vararg fields: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fields.forEach { field -> digest.update("${field.toByteArray(Charsets.UTF_8).size}:$field".toByteArray(Charsets.UTF_8)) }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
