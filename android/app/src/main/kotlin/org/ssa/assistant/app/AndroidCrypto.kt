package org.ssa.assistant.app

import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.ssa.assistant.core.store.Crypto
import org.ssa.assistant.core.store.JvmCrypto

/**
 * [Crypto] on Android: [JvmCrypto]'s PBKDF2/AES-GCM for a PIN session, plus a
 * device key for a session started without one.
 *
 * The device key lives in the Android Keystore under [ALIAS]. It is generated
 * on first use, is not extractable, and is never included in a backup: the
 * Keystore is the phone's, so the file it encrypts cannot be read anywhere
 * else. This is the whole protection for the user who skipped the PIN.
 *
 * It sits in `:app`, not `:core`, because `:core`'s JVM target has no
 * Keystore; the Swift side implements the same four members with the Keychain.
 */
class AndroidCrypto(private val base: JvmCrypto = JvmCrypto()) : Crypto by base {

    /**
     * Whether the phone has a loadable Android Keystore. Deliberately does not
     * create the key: Setup asks this on the main thread before any session
     * exists, and key generation is the slow part.
     */
    override fun deviceKeyAvailable(): Boolean = try {
        keyStore().load(null)
        true
    } catch (e: Exception) {
        false
    }

    override fun encryptWithDeviceKey(iv: ByteArray, plaintext: ByteArray): ByteArray? = try {
        val k = key() ?: return null
        Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(128, iv)) }
            .doFinal(plaintext)
    } catch (e: Exception) {
        null
    }

    override fun decryptWithDeviceKey(iv: ByteArray, ciphertext: ByteArray): ByteArray? = try {
        val k = key() ?: return null
        Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, iv)) }
            .doFinal(ciphertext)
    } catch (e: Exception) {
        null
    }

    /** Delete the device key. Only Erase does this; discarding a session does not. */
    override fun forgetDeviceKey() {
        try {
            keyStore().apply { load(null) }.deleteEntry(ALIAS)
        } catch (e: Exception) {
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER)

    /** The device key, created on first use, or null when the Keystore refuses. */
    private fun key(): SecretKey? = try {
        val store = keyStore().apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey) ?: generate(store)
    } catch (e: Exception) {
        null
    }

    private fun generate(store: KeyStore): SecretKey? = try {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                // The IV comes from SecureRandom exactly as on the PIN path, so
                // the caller supplies it and the Keystore must accept one.
                .setRandomizedEncryptionRequired(false)
                .build(),
        )
        generator.generateKey()
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val ALIAS = "org.ssa.assistant.session.v1"
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
