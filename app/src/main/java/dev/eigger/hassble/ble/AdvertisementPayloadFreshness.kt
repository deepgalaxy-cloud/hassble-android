package dev.eigger.hassble.ble

import dev.eigger.hassble.config.SourceField
import java.util.Locale

/**
 * Tracks when a source field was actually present in a BLE scan report.
 *
 * Android can deliver one device's ADV_IND and SCAN_RSP as separate ScanResults.
 * The scanner merges their cached fields to evaluate a profile's AND-match, but a
 * cached field must only be decoded once for each newly observed source report.
 * Repeated scan responses must not make an old service-data measurement look new.
 */
internal class AdvertisementPayloadFreshness {

    private data class PayloadKey(
        val macAddress: String,
        val field: SourceField,
        val identity: String,
    )

    private data class DeliveryKey(
        val deviceId: String,
        val payload: PayloadKey,
    )

    private data class Generation(
        val number: Long,
        val recordedAtMs: Long,
    )

    private val generations = mutableMapOf<PayloadKey, Generation>()
    private val deliveredGenerations = mutableMapOf<DeliveryKey, Long>()

    @Synchronized
    fun record(
        macAddress: String,
        field: SourceField,
        identity: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        val key = payloadKey(macAddress, field, identity)
        val next = (generations[key]?.number ?: 0L) + 1L
        generations[key] = Generation(next, nowMs)
        return next
    }

    /**
     * Returns the newest unconsumed source-report generation for this profile.
     * A scan response can consume a pending ADV_IND generation once, but a later
     * scan response with no new source data receives null.
     */
    @Synchronized
    fun pending(
        deviceId: String,
        macAddress: String,
        field: SourceField,
        identity: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Long? {
        val key = payloadKey(macAddress, field, identity)
        val generation = generations[key] ?: return null
        if (nowMs - generation.recordedAtMs > MAX_PENDING_AGE_MS) return null
        val consumer = DeliveryKey(deviceId, key)
        return generation.number.takeIf { it > (deliveredGenerations[consumer] ?: 0L) }
    }

    @Synchronized
    fun markDelivered(
        deviceId: String,
        macAddress: String,
        field: SourceField,
        identity: String,
        generation: Long,
    ) {
        val key = payloadKey(macAddress, field, identity)
        val consumer = DeliveryKey(deviceId, key)
        val current = generations[key]?.number ?: return
        if (generation <= current) {
            deliveredGenerations[consumer] = maxOf(deliveredGenerations[consumer] ?: 0L, generation)
        }
    }

    @Synchronized
    fun clearAddress(macAddress: String) {
        val normalized = normalizeMac(macAddress)
        generations.keys.removeAll { it.macAddress == normalized }
        deliveredGenerations.keys.removeAll { it.payload.macAddress == normalized }
    }

    private fun payloadKey(macAddress: String, field: SourceField, identity: String) =
        PayloadKey(normalizeMac(macAddress), field, identity.uppercase(Locale.ROOT))

    private fun normalizeMac(value: String) =
        value.uppercase(Locale.ROOT).replace('-', ':')

    private companion object {
        const val MAX_PENDING_AGE_MS = 60_000L
    }
}
