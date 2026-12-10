package dev.eigger.hassble.config

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts long-lived credentials with a non-exportable AES key held by Android Keystore.
 *
 * DataStore contains a version marker, a fresh GCM IV, and authenticated ciphertext.
 * The Keystore key itself is never written to DataStore or exported by this class.
 */
internal object CredentialCipher {
    private const val KEY_ALIAS = "dev.eigger.hassble.credentials.v1"
    private const val ENCRYPTED_PREFIX = "enc:v1:"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_IV_LENGTH_BYTES = 12
    private const val GCM_TAG_LENGTH_BITS = 128

    fun isEncrypted(value: String): Boolean = value.startsWith(ENCRYPTED_PREFIX)

    fun encrypt(plaintext: String, preferenceName: String): String {
        if (plaintext.isEmpty()) return plaintext

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(additionalAuthenticatedData(preferenceName))

        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val iv = cipher.iv

        return ENCRYPTED_PREFIX +
            Base64.encodeToString(iv, Base64.NO_WRAP) +
            ":" +
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
    }

    fun decrypt(storedValue: String, preferenceName: String): String {
        if (!isEncrypted(storedValue)) return storedValue

        val payload = storedValue.removePrefix(ENCRYPTED_PREFIX)
        val separator = payload.indexOf(':')
        require(separator > 0 && separator < payload.lastIndex) {
            "Invalid encrypted credential format"
        }

        val iv = Base64.decode(payload.substring(0, separator), Base64.NO_WRAP)
        require(iv.size == GCM_IV_LENGTH_BYTES) { "Invalid encrypted credential IV" }
        val ciphertext = Base64.decode(payload.substring(separator + 1), Base64.NO_WRAP)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateKey(),
            GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv),
        )
        cipher.updateAAD(additionalAuthenticatedData(preferenceName))

        return String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
    }

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply {
            load(null)
        }

        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore",
        )
        keyGenerator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )

        return keyGenerator.generateKey()
    }

    private fun additionalAuthenticatedData(preferenceName: String): ByteArray =
        "$KEY_ALIAS:$preferenceName".toByteArray(StandardCharsets.UTF_8)
}

/**
 * One-time, idempotent migration of credentials previously stored in plaintext.
 * DataStore runs this migration before exposing its preferences to repository consumers.
 */
internal class CredentialEncryptionMigration : DataMigration<Preferences> {
    // Remove settings for the retired remote config provider. The encrypted local config
    // file is independent and is deliberately not modified by this preference migration.
    private val legacyRemoteConfigKeys: List<Preferences.Key<*>> = listOf(
        stringPreferencesKey("git_url"),
        stringPreferencesKey("git_token"),
        booleanPreferencesKey("local_config_enabled"),
    )

    private val credentialKeys = listOf(
        stringPreferencesKey("ha_token"),
        stringPreferencesKey("ha_refresh_token"),
        stringPreferencesKey("tuya_cloud_access_id"),
        stringPreferencesKey("tuya_cloud_access_secret"),
    )

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        legacyRemoteConfigKeys.any { currentData.contains(it) } ||
            credentialKeys.any { key ->
                val value = currentData[key]
                !value.isNullOrEmpty() && !CredentialCipher.isEncrypted(value)
            }

    override suspend fun migrate(currentData: Preferences): Preferences {
        val updated = currentData.toMutablePreferences()

        credentialKeys.forEach { key ->
            val value = updated[key]
            if (!value.isNullOrEmpty() && !CredentialCipher.isEncrypted(value)) {
                updated[key] = CredentialCipher.encrypt(value, key.name)
            }
        }
        legacyRemoteConfigKeys.forEach { updated.remove(it) }

        return updated
    }

    override suspend fun cleanUp() = Unit
}
