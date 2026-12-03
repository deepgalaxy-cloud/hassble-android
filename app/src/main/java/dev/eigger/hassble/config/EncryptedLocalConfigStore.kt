package dev.eigger.hassble.config

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Stores imported config.yaml only as authenticated ciphertext in app-private internal
 * storage. The encryption key is generated and retained by Android Keystore.
 *
 * An encrypted backup is retained during replacement so an interrupted import cannot
 * destroy the previous working configuration.
 */
class EncryptedLocalConfigStore(private val file: File) {
    private val backupFile: File get() = File(file.parentFile, "${file.name}.bak")
    private val temporaryFile: File get() = File(file.parentFile, "${file.name}.tmp")

    fun exists(): Boolean = file.exists() || backupFile.exists()

    fun readText(): String? {
        val candidates = listOf(file, backupFile).filter { it.isFile }
        if (candidates.isEmpty()) return null

        var lastError: Exception? = null
        for (candidate in candidates) {
            try {
                return CredentialCipher.decrypt(candidate.readText(Charsets.UTF_8), ASSOCIATED_DATA)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException(
            "The locally stored configuration could not be decrypted or is damaged",
            lastError,
        )
    }

    fun saveText(yaml: String) {
        require(yaml.isNotBlank()) { "Configuration YAML is empty" }
        val bytes = yaml.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_CONFIG_BYTES) {
            "Configuration YAML exceeds the ${MAX_CONFIG_BYTES / 1024} KB limit"
        }

        val parent = file.parentFile ?: throw IOException("Local configuration directory is unavailable")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Could not create local configuration directory")
        }

        val encrypted = CredentialCipher.encrypt(yaml, ASSOCIATED_DATA).toByteArray(Charsets.UTF_8)
        FileOutputStream(temporaryFile).use { output ->
            output.write(encrypted)
            output.fd.sync()
        }

        if (file.exists()) {
            if (backupFile.exists() && !backupFile.delete()) {
                temporaryFile.delete()
                throw IOException("Could not rotate the previous local configuration backup")
            }
            if (!file.renameTo(backupFile)) {
                temporaryFile.delete()
                throw IOException("Could not preserve the previous local configuration")
            }
        }

        if (!temporaryFile.renameTo(file)) {
            if (backupFile.exists() && !file.exists()) backupFile.renameTo(file)
            temporaryFile.delete()
            throw IOException("Could not activate the newly imported local configuration")
        }

        // Keep the previous encrypted version as a one-generation recovery copy.
    }

    companion object {
        const val MAX_CONFIG_BYTES = 1_048_576
        private const val ASSOCIATED_DATA = "hassble:local-config-yaml:v1"
    }
}
