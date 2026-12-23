package de.fgna.pocketdev

import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.Security
import java.security.cert.Certificate
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import javax.crypto.spec.SecretKeySpec

/** Robolectric has no Android Keystore. One fixed key lets tests cover the real encrypted storage path. */
internal object FakeAndroidKeyStore {
    fun install() {
        if (Security.getProvider(NAME) == null) Security.addProvider(Services())
    }

    private const val NAME = "FakeAndroidKeyStore"

    @Suppress("DEPRECATION")
    private class Services : Provider(NAME, 1.0, "Test key store") {
        init { put("KeyStore.AndroidKeyStore", Spi::class.java.name) }
    }

    class Spi : KeyStoreSpi() {
        override fun engineGetKey(alias: String?, password: CharArray?): Key = SecretKeySpec(ByteArray(32) { 7 }, "AES")
        override fun engineGetCertificateChain(alias: String?): Array<Certificate>? = null
        override fun engineGetCertificate(alias: String?): Certificate? = null
        override fun engineGetCreationDate(alias: String?): Date? = null
        override fun engineSetKeyEntry(alias: String?, key: Key?, password: CharArray?, chain: Array<out Certificate>?) = Unit
        override fun engineSetKeyEntry(alias: String?, key: ByteArray?, chain: Array<out Certificate>?) = Unit
        override fun engineSetCertificateEntry(alias: String?, cert: Certificate?) = Unit
        override fun engineDeleteEntry(alias: String?) = Unit
        override fun engineAliases(): Enumeration<String> = Collections.emptyEnumeration()
        override fun engineContainsAlias(alias: String?) = true
        override fun engineSize() = 1
        override fun engineIsKeyEntry(alias: String?) = true
        override fun engineIsCertificateEntry(alias: String?) = false
        override fun engineGetCertificateAlias(cert: Certificate?): String? = null
        override fun engineStore(stream: OutputStream?, password: CharArray?) = Unit
        override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
    }
}
