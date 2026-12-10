package id.my.amzadin14.obs.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Host(
    val id: String,
    val name: String,
    val address: String,
    val port: Int = 4455,
    val password: String? = null,
    val autoConnect: Boolean = false,
)

interface SecretCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String
}

private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
private const val GCM_IV_LENGTH_BYTES = 12
private const val GCM_TAG_LENGTH_BITS = 128

internal fun encryptAesGcm(key: SecretKey, plaintext: String): String {
    val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
    cipher.init(Cipher.ENCRYPT_MODE, key)
    val iv = cipher.iv
    require(iv.size == GCM_IV_LENGTH_BYTES) { "Unexpected GCM IV length: ${iv.size}" }
    val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
    val combined = ByteArray(iv.size + encrypted.size)
    System.arraycopy(iv, 0, combined, 0, iv.size)
    System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
    return Base64.getEncoder().encodeToString(combined)
}

internal fun decryptAesGcm(key: SecretKey, encoded: String): String {
    val combined = Base64.getDecoder().decode(encoded)
    require(combined.size > GCM_IV_LENGTH_BYTES) { "Encrypted payload too short" }
    val iv = combined.copyOfRange(0, GCM_IV_LENGTH_BYTES)
    val ciphertext = combined.copyOfRange(GCM_IV_LENGTH_BYTES, combined.size)
    val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
    return cipher.doFinal(ciphertext).toString(Charsets.UTF_8)
}

class AndroidKeystoreCipher(
    private val keyAlias: String = "obs_control_host_passwords_v1",
) : SecretCipher {
    private val keyStore: KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    override fun encrypt(plaintext: String): String = encryptAesGcm(getOrCreateKey(), plaintext)

    override fun decrypt(ciphertext: String): String = decryptAesGcm(getOrCreateKey(), ciphertext)

    private fun getOrCreateKey(): SecretKey {
        val existing = (keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry)?.secretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }
}

@Serializable
private data class PersistedHost(
    val id: String,
    val name: String,
    val address: String,
    val port: Int,
    val encryptedPassword: String? = null,
    val autoConnect: Boolean = false,
)

class HostStore(
    private val storageFile: File,
    private val cipher: SecretCipher,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val _hosts = MutableStateFlow(loadFromDisk())
    val hosts: StateFlow<List<Host>> = _hosts.asStateFlow()

    @Synchronized
    fun upsertHost(host: Host) {
        val normalized = if (host.autoConnect) {
            _hosts.value.map { it.copy(autoConnect = false) }
        } else {
            _hosts.value
        }
        val idx = normalized.indexOfFirst { it.id == host.id }
        val updated = if (idx >= 0) {
            normalized.toMutableList().apply { set(idx, host) }
        } else {
            normalized + host
        }
        _hosts.value = updated
        saveToDisk(updated)
    }

    @Synchronized
    fun deleteHost(id: String) {
        val updated = _hosts.value.filterNot { it.id == id }
        _hosts.value = updated
        saveToDisk(updated)
    }

    fun autoConnectHost(): Host? = _hosts.value.firstOrNull { it.autoConnect }

    private fun loadFromDisk(): List<Host> {
        if (!storageFile.exists()) return emptyList()
        val raw = runCatching { storageFile.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: return emptyList()
        val persisted = runCatching { json.decodeFromString<List<PersistedHost>>(raw) }
            .getOrDefault(emptyList())
        return persisted.map { item ->
            val decrypted = item.encryptedPassword?.let { enc ->
                runCatching { cipher.decrypt(enc) }.getOrNull()
            }
            Host(
                id = item.id,
                name = item.name,
                address = item.address,
                port = item.port,
                password = decrypted,
                autoConnect = item.autoConnect,
            )
        }
    }

    private fun saveToDisk(hosts: List<Host>) {
        storageFile.parentFile?.mkdirs()
        val persisted = hosts.map { host ->
            PersistedHost(
                id = host.id,
                name = host.name,
                address = host.address,
                port = host.port,
                encryptedPassword = host.password?.takeIf { it.isNotEmpty() }?.let { cipher.encrypt(it) },
                autoConnect = host.autoConnect,
            )
        }
        storageFile.writeText(json.encodeToString(persisted))
    }
}
