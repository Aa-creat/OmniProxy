package io.github.aacreat.omniproxy.core.data

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and decrypts sensitive preferences using hardware-backed Android Keystore
 * AES-256-GCM (StrongBox when available, TEE otherwise) with per-field AAD binding.
 */
object CryptoHelper {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "omniproxy_prefs_aes_key_v2"
    private const val LEGACY_KEY_ALIAS = "omniproxy_prefs_aes_key"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_BITS = 128
    private const val ENC_V1_PREFIX = "enc_v1:"
    private const val ENC_V2_PREFIX = "enc_v2:"
    private const val PASSPHRASE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

    private val secureRandom = SecureRandom()

    fun generateRandomPassphrase(length: Int = 12): String {
        val sb = StringBuilder(length)
        repeat(length) {
            sb.append(PASSPHRASE_CHARS[secureRandom.nextInt(PASSPHRASE_CHARS.length)])
        }
        return sb.toString()
    }

    /**
     * Encrypts [plaintext] with AES-256-GCM bound to [aad] (the preference key name).
     * Never silently falls back to plaintext if Keystore encryption fails.
     */
    fun encrypt(plaintext: String, aad: String = ""): String {
        if (plaintext.isEmpty()) return ""
        val plainBytes = plaintext.toByteArray(Charsets.UTF_8)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey(KEY_ALIAS))
            if (aad.isNotEmpty()) {
                cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
            }
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainBytes)
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            ENC_V2_PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        } finally {
            plainBytes.fill(0)
        }
    }

    /**
     * Decrypts [stored] value, verifying [aad] for v2 ciphertexts and supporting legacy v1/plaintext migration.
     */
    fun decrypt(stored: String, aad: String = ""): String {
        if (stored.isEmpty()) return ""
        return when {
            stored.startsWith(ENC_V2_PREFIX) -> decryptWithAlias(
                encoded = stored.removePrefix(ENC_V2_PREFIX),
                alias = KEY_ALIAS,
                aad = aad
            )
            stored.startsWith(ENC_V1_PREFIX) -> decryptWithAlias(
                encoded = stored.removePrefix(ENC_V1_PREFIX),
                alias = LEGACY_KEY_ALIAS,
                aad = ""
            )
            else -> stored
        }
    }

    private fun decryptWithAlias(encoded: String, alias: String, aad: String): String {
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= GCM_IV_LENGTH) return ""
            val iv = combined.copyOfRange(0, GCM_IV_LENGTH)
            val ciphertext = combined.copyOfRange(GCM_IV_LENGTH, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val key = getExistingSecretKey(alias) ?: return ""
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            if (aad.isNotEmpty()) {
                cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
            }
            val plainBytes = cipher.doFinal(ciphertext)
            try {
                String(plainBytes, Charsets.UTF_8)
            } finally {
                plainBytes.fill(0)
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun getExistingSecretKey(alias: String): SecretKey? {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return keyStore.getKey(alias, null) as? SecretKey
    }

    private fun getOrCreateSecretKey(alias: String): SecretKey {
        getExistingSecretKey(alias)?.let { return it }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                return generateKey(alias, useStrongBox = true)
            } catch (_: StrongBoxUnavailableException) {
                // Fall back to TEE-backed Keystore when StrongBox is absent
            }
        }
        return generateKey(alias, useStrongBox = false)
    }

    private fun generateKey(alias: String, useStrongBox: Boolean): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)

        if (useStrongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setIsStrongBoxBacked(true)
        }
        keyGenerator.init(builder.build())
        return keyGenerator.generateKey()
    }
}
