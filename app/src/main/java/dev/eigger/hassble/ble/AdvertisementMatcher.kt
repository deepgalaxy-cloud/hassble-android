package dev.eigger.hassble.ble

import dev.eigger.hassble.config.MatchConfig

/**
 * 광고 패킷 매칭. match에 지정된 **모든** 조건을 만족해야 한다 (AND).
 * 예: service_data_uuid + manufacturer_id 둘 다 있으면 둘 다 일치해야 Jaalee로 인식.
 */
object AdvertisementMatcher {

    fun matches(
        match: MatchConfig,
        deviceAddress: String,
        deviceName: String,
        hasServiceUuid: (String) -> Boolean,
        manufacturerPayload: (Int) -> ByteArray?,
    ): Boolean {
        // An incomplete identity must never fall back to matching every device of the same model.
        if (match.manufacturerHexExact != null && match.manufacturerId == null) return false
        val checks = mutableListOf<() -> Boolean>()

        match.mac?.let { mac ->
            checks += { mac.equals(deviceAddress, ignoreCase = true) }
        }
        match.serviceDataUuid?.let { uuid ->
            checks += { hasServiceUuid(uuid) }
        }
        match.namePrefix?.let { prefix ->
            checks += { deviceName.startsWith(prefix, ignoreCase = true) }
        }
        match.manufacturerId?.let { id ->
            checks += {
                val payload = manufacturerPayload(id)
                payload != null &&
                    (match.manufacturerHexExact?.let { exact ->
                        exact.isNotEmpty() && exact.length == payload.size * 2 &&
                            bytesToHex(payload).equals(exact, ignoreCase = true)
                    } ?: true) &&
                    (match.manufacturerMinLength?.let { min -> payload.size >= min } ?: true) &&
                    (match.manufacturerHexPrefix?.let { prefix ->
                        bytesToHex(payload).startsWith(prefix, ignoreCase = true)
                    } ?: true)
            }
        }

        return checks.isNotEmpty() && checks.all { it() }
    }

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { String.format("%02X", it) }
}
