package dev.eigger.hassble.ble

import dev.eigger.hassble.config.SourceField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AdvertisementPayloadFreshnessTest {

    private val mac = "DC:23:4D:E5:EF:05"
    private val uuid = "0000fd50-0000-1000-8000-00805f9b34fb"

    @Test
    fun `scan response can complete a pending service data report only once`() {
        val tracker = AdvertisementPayloadFreshness()

        val serviceGeneration = tracker.record(mac, SourceField.service_data, uuid)
        // Manufacturer data arrives in the separate SCAN_RSP, but it does not create
        // another service-data generation.
        tracker.record(mac, SourceField.manufacturer_data, "2000")

        assertEquals(
            serviceGeneration,
            tracker.pending("hc0102_soil", mac, SourceField.service_data, uuid.uppercase()),
        )

        tracker.markDelivered(
            "hc0102_soil",
            mac,
            SourceField.service_data,
            uuid,
            serviceGeneration,
        )

        assertNull(tracker.pending("hc0102_soil", mac, SourceField.service_data, uuid))
    }

    @Test
    fun `identical bytes in a later advertisement are a new generation`() {
        val tracker = AdvertisementPayloadFreshness()

        val first = tracker.record(mac, SourceField.service_data, uuid)
        tracker.markDelivered("hc0102_soil", mac, SourceField.service_data, uuid, first)

        // record() is called for a newly received report, not based on payload equality.
        val second = tracker.record(mac, SourceField.service_data, uuid)

        assertEquals(first + 1L, second)
        assertEquals(second, tracker.pending("hc0102_soil", mac, SourceField.service_data, uuid))
    }

    @Test
    fun `unmatched payload expires instead of becoming a late reading`() {
        val tracker = AdvertisementPayloadFreshness()
        tracker.record(mac, SourceField.service_data, uuid, nowMs = 1_000L)

        assertEquals(1L, tracker.pending("hc0102_soil", mac, SourceField.service_data, uuid, nowMs = 60_000L))
        assertNull(tracker.pending("hc0102_soil", mac, SourceField.service_data, uuid, nowMs = 61_001L))
    }

    @Test
    fun `each device profile consumes its own copy of a source report`() {
        val tracker = AdvertisementPayloadFreshness()
        val generation = tracker.record(mac, SourceField.service_data, uuid)

        tracker.markDelivered("hc0102_soil", mac, SourceField.service_data, uuid, generation)

        assertNull(tracker.pending("hc0102_soil", mac, SourceField.service_data, uuid))
        assertEquals(generation, tracker.pending("another_profile", mac, SourceField.service_data, uuid))
    }

    @Test
    fun `clearing a mac also clears its generation history`() {
        val tracker = AdvertisementPayloadFreshness()
        val first = tracker.record(mac, SourceField.service_data, uuid)
        tracker.markDelivered("hc0102_soil", mac, SourceField.service_data, uuid, first)

        tracker.clearAddress(mac)

        assertNull(tracker.pending("hc0102_soil", mac, SourceField.service_data, uuid))
        assertEquals(1L, tracker.record(mac, SourceField.service_data, uuid))
    }
}
