package dev.eigger.hassble.config

import kotlinx.serialization.Serializable

/** Tuya Cloud API credentials are stored locally and encrypted with Android Keystore. */
data class TuyaCloudSettings(
    val baseUrl: String = "",
    val accessId: String = "",
    val accessSecret: String = "",
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && accessId.isNotBlank() && accessSecret.isNotBlank()
}

/** Rotated BLE credentials returned by Tuya Cloud; serialized only inside an encrypted DataStore value. */
@Serializable
data class TuyaCredentialOverride(
    val localKey: String,
    val uuid: String?,
)
