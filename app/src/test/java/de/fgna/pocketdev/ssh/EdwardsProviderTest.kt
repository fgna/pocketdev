package de.fgna.pocketdev.ssh

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import org.junit.Assert.*
import org.junit.Test

/** The fallback for Android versions without Edwards curves must interoperate with a standard implementation. */
class EdwardsProviderTest {
    private val provider = EdwardsProvider.standalone()

    @Test fun ed25519SignaturesInteroperate() {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val factory = KeyFactory.getInstance("Ed25519", provider)
        val data = "exchange hash".toByteArray()
        val signature = Signature.getInstance("Ed25519", provider).run {
            initSign(factory.generatePrivate(PKCS8EncodedKeySpec(pair.private.encoded)))
            update(data)
            sign()
        }
        assertTrue(Signature.getInstance("Ed25519").run { initVerify(pair.public); update(data); verify(signature) })
        assertTrue(Signature.getInstance("Ed25519", provider).run {
            initVerify(factory.generatePublic(X509EncodedKeySpec(pair.public.encoded))); update(data); verify(signature)
        })
    }

    @Test fun everyRegisteredServiceExistsInTheBundledLibrary() {
        // The JVM only allows signed jars to provide key agreement, so its class is loaded directly.
        assertEquals(6, provider.services.size)
        provider.services.forEach { assertNotNull(Class.forName(it.className).getDeclaredConstructor().newInstance()) }
    }

    @Test fun installsOnceAndNeverReplacesThePlatform() {
        EdwardsProvider.install()
        EdwardsProvider.install()
        assertEquals(1, java.security.Security.getProviders().count { it.name == provider.name })
        assertNotEquals(provider.name, KeyFactory.getInstance("Ed25519").provider.name)
    }
}
