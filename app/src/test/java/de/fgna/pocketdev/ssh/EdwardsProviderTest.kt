package de.fgna.pocketdev.ssh

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import org.junit.Assert.*
import org.junit.Test

/** The bundled services must interoperate with a standard implementation. */
class EdwardsProviderTest {
    private val provider = EdwardsProvider.providers().first()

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
        val services = EdwardsProvider.providers().flatMap { it.services }
        assertEquals(6, services.size)
        services.forEach { assertNotNull(Class.forName(it.className).getDeclaredConstructor().newInstance()) }
    }

    @Test fun installsOnceAndTakesOnlyEd25519FromThePlatform() {
        EdwardsProvider.install()
        EdwardsProvider.install()
        val ours = EdwardsProvider.providers().map { it.name }
        assertEquals(ours, java.security.Security.getProviders().map { it.name }.filter { it in ours })
        assertEquals(ours.first(), KeyFactory.getInstance("Ed25519").provider.name)
        assertFalse(KeyFactory.getInstance("X25519").provider.name in ours)
    }
}
