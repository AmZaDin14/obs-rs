package id.my.amzadin14.obs.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.GeneralSecurityException
import javax.crypto.spec.SecretKeySpec

class HostStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class ReversingTestCipher : SecretCipher {
        override fun encrypt(plaintext: String): String = "enc:${plaintext.reversed()}"
        override fun decrypt(ciphertext: String): String {
            require(ciphertext.startsWith("enc:"))
            return ciphertext.removePrefix("enc:").reversed()
        }
    }

    @Test
    fun aesGcmRoundTripProducesUniqueCiphertextsAndRejectsTampering() {
        val rawKey = ByteArray(32) { it.toByte() }
        val key = SecretKeySpec(rawKey, "AES")

        val c1 = encryptAesGcm(key, "venue-secret-2026")
        val c2 = encryptAesGcm(key, "venue-secret-2026")

        assertNotEquals(c1, c2)
        assertFalse(c1.contains("venue-secret-2026"))
        assertEquals("venue-secret-2026", decryptAesGcm(key, c1))
        assertEquals("venue-secret-2026", decryptAesGcm(key, c2))

        val tampered = c1.dropLast(2) + if (c1.endsWith("AA")) "BB" else "AA"
        var threw = false
        try {
            decryptAesGcm(key, tampered)
        } catch (_: GeneralSecurityException) {
            threw = true
        }
        assertTrue("Tampered ciphertext must fail GCM authentication", threw)
    }

    @Test
    fun savesHostsWithEncryptedPasswordsAndNeverWritesPlaintextToDisk() {
        val file = File(tempFolder.root, "hosts.json")
        val store = HostStore(file, ReversingTestCipher())

        store.upsertHost(
            Host(
                id = "lan",
                name = "Desktop LAN",
                address = "192.168.1.50",
                port = 4455,
                password = "super-secret-password",
                autoConnect = true,
            )
        )

        val diskJson = file.readText()
        assertFalse("Plaintext password must never be written to disk", diskJson.contains("super-secret-password"))

        val reloaded = HostStore(file, ReversingTestCipher())
        assertEquals(1, reloaded.hosts.value.size)
        val loaded = reloaded.hosts.value.first()
        assertEquals("Desktop LAN", loaded.name)
        assertEquals("192.168.1.50", loaded.address)
        assertEquals(4455, loaded.port)
        assertEquals("super-secret-password", loaded.password)
        assertTrue(loaded.autoConnect)
    }

    @Test
    fun autoConnectPreferenceIsExclusiveAndDeleteRemovesHost() {
        val file = File(tempFolder.root, "hosts.json")
        val store = HostStore(file, ReversingTestCipher())

        store.upsertHost(
            Host(id = "h1", name = "LAN", address = "192.168.1.10", port = 4455, autoConnect = true)
        )
        store.upsertHost(
            Host(id = "h2", name = "WireGuard", address = "10.8.0.2", port = 4455, autoConnect = true)
        )

        val hosts = store.hosts.value
        assertEquals(2, hosts.size)
        assertFalse(hosts.first { it.id == "h1" }.autoConnect)
        assertTrue(hosts.first { it.id == "h2" }.autoConnect)
        assertEquals("h2", store.autoConnectHost()?.id)

        store.deleteHost("h2")
        assertEquals(1, store.hosts.value.size)
        assertNull(store.autoConnectHost())
    }
}
