package de.fgna.pocketdev.ssh

import java.security.Provider
import java.security.Security

/**
 * Supplies Ed25519 and X25519 from the bundled Bouncy Castle classes where Android's own providers lack
 * them, and the key factory that SSHJ requests as "ECDSA" while platforms only name it "EC". It is appended last and registers nothing else, so platform implementations keep precedence and
 * Android's built-in "BC" provider is never replaced.
 */
internal object EdwardsProvider {
    private const val NAME = "PocketDevEdwards"
    private const val PACKAGE = "org.bouncycastle.jcajce.provider.asymmetric.edec"

    @Suppress("DEPRECATION") // The String-version constructor needs API 28.
    private class Services : Provider(NAME, 1.0, "Ed25519 and X25519 for SSH") {
        init {
            put("Signature.Ed25519", "$PACKAGE.SignatureSpi\$Ed25519")
            put("KeyFactory.Ed25519", "$PACKAGE.KeyFactorySpi\$Ed25519")
            put("KeyFactory.X25519", "$PACKAGE.KeyFactorySpi\$X25519")
            put("KeyPairGenerator.X25519", "$PACKAGE.KeyPairGeneratorSpi\$X25519")
            put("KeyAgreement.X25519", "$PACKAGE.KeyAgreementSpi\$X25519")
            put("KeyFactory.ECDSA", "org.bouncycastle.jcajce.provider.asymmetric.ec.KeyFactorySpi\$EC")
        }
    }

    @Synchronized fun install() {
        if (Security.getProvider(NAME) == null) Security.addProvider(Services())
    }

    /** Test seam: the services as Android versions without native support would resolve them. */
    internal fun standalone(): Provider = Services()
}
