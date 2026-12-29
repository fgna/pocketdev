package de.fgna.pocketdev.transfer

import de.fgna.pocketdev.ssh.SshProfile

/** A snapshot belongs to the account and directory that produced it, never the active tab. */
data class WorkspaceListing(val profile: SshProfile, val directory: RemoteDirectoryListing) {
    val selectableNames: Set<String> get() = directory.files.filter {
        it.regular && !it.directory && !it.name.startsWith(".") && runCatching { transferName(it.name) }.isSuccess
    }.map { it.name }.toSet()

    fun selected(names: Set<String>): List<String> {
        require(names.isNotEmpty() && selectableNames.containsAll(names)) { "Select regular files from this listing." }
        return directory.files.map { it.name }.filter { it in names }
    }

    fun matches(current: SshProfile): Boolean = profile.id == current.id &&
        profile.sameAccount(current) && profile.hostKeySha256 == current.hostKeySha256 &&
        profile.authMode == current.authMode && current.hostKeySha256.isNotBlank()
}
