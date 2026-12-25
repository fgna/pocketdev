package de.fgna.pocketdev.ssh

import java.security.Provider
import java.security.Security

/**
 * Supplies what SSHJ needs from the bundled Bouncy Castle classes and never replaces Android's built-in "BC" provider.
 *
 * Ed25519 comes first. Newer Android versions have their own, but its keys call their algorithm "1.3.101.112". SSHJ does
 * not know that name, so it could neither sign in with such a key nor read a server's Ed25519 host key.
 *
 * The rest comes last, so that the platform keeps precedence: X25519, which older versions lack, and the key factory that
 * SSHJ requests as "ECDSA" while platforms only name it "EC".
 */
internal object EdwardsProvider {
    private const val EDEC = "org.bouncycastle.jcajce.provider.asymmetric.edec"

    @Suppress("DEPRECATION") // The String-version constructor needs API 28.
    private class Services(name: String, info: String, services: Map<String, String>) : Provider(name, 1.0, info) {
        init {
            putAll(services)
        }
    }

    private fun ed25519(): Provider = Services("PocketDevEd25519", "Ed25519 for SSH", mapOf(
        "Signature.Ed25519" to "$EDEC.SignatureSpi\$Ed25519",
        "KeyFactory.Ed25519" to "$EDEC.KeyFactorySpi\$Ed25519",
    ))

    private fun fallback(): Provider = Services("PocketDevEdwards", "X25519 and ECDSA for SSH", mapOf(
        "KeyFactory.X25519" to "$EDEC.KeyFactorySpi\$X25519",
        "KeyPairGenerator.X25519" to "$EDEC.KeyPairGeneratorSpi\$X25519",
        "KeyAgreement.X25519" to "$EDEC.KeyAgreementSpi\$X25519",
        "KeyFactory.ECDSA" to "org.bouncycastle.jcajce.provider.asymmetric.ec.KeyFactorySpi\$EC",
    ))

    @Synchronized fun install() {
        // Both do nothing if a provider of that name is already there.
        Security.insertProviderAt(ed25519(), 1)
        Security.addProvider(fallback())
    }

    /** Test seam: what [install] adds, in this order. */
    internal fun providers(): List<Provider> = listOf(ed25519(), fallback())
}
