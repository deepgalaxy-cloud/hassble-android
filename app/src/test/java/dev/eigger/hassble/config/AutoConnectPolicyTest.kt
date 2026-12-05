package dev.eigger.hassble.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoConnectPolicyTest {

    @Test
    fun `YAML auto_connect false creates a default-disabled ID only for GATT and OBD`() {
        val devices = listOf(
            DeviceConfig(
                id = "tuya",
                name = "Tuya sensor",
                source = Source.gatt_notify,
                gatt = GattConfig(serviceUuid = "FD50", notifyCharUuid = "0001", autoConnect = false),
            ),
            DeviceConfig(
                id = "obd",
                name = "OBD",
                source = Source.obd,
                obd = ObdConfig(autoConnect = false),
            ),
            DeviceConfig(
                id = "advertisement",
                name = "Beacon",
                source = Source.advertisement,
            ),
        )
        assertEquals(setOf("tuya", "obd"), AutoConnectPolicy.configDisabledIds(devices))
    }

    @Test
    fun `YAML false is the default but explicit user ON wins`() {
        assertEquals(
            setOf("obd"),
            AutoConnectPolicy.effectiveDisabledIds(
                configDisabledIds = setOf("tuya", "obd"),
                userOverrides = mapOf("tuya" to true),
            ),
        )
    }

    @Test
    fun `explicit user OFF wins over YAML true`() {
        assertEquals(
            setOf("tuya"),
            AutoConnectPolicy.effectiveDisabledIds(
                configDisabledIds = emptySet(),
                userOverrides = mapOf("tuya" to false),
            ),
        )
    }

    @Test
    fun `changing YAML default is applied when no user override exists`() {
        assertTrue(AutoConnectPolicy.effectiveDisabledIds(setOf("tuya"), emptyMap()).contains("tuya"))
        assertFalse(AutoConnectPolicy.effectiveDisabledIds(emptySet(), emptyMap()).contains("tuya"))
    }

    @Test
    fun `legacy disabled IDs migrate as explicit user OFF overrides`() {
        assertEquals(
            mapOf("tuya" to false, "obd" to false),
            AutoConnectPolicy.migrateLegacyDisabledIds(setOf("tuya", "obd")),
        )
    }

    @Test
    fun `removed device overrides are pruned`() {
        assertEquals(
            mapOf("tuya" to false),
            AutoConnectPolicy.pruneOverrides(
                activeDeviceIds = setOf("tuya"),
                userOverrides = mapOf("tuya" to false, "removed" to false),
            ),
        )
    }

    @Test
    fun `retry is limited to enabled GATT or OBD devices with a MAC and enabled sensors`() {
        assertTrue(
            AutoConnectPolicy.shouldRelaunchConnectionJob(
                Source.gatt_notify, true, "AA:BB:CC:DD:EE:FF", true,
            ),
        )
        assertTrue(
            AutoConnectPolicy.shouldRelaunchConnectionJob(
                Source.obd, true, "AA:BB:CC:DD:EE:FF", true,
            ),
        )
        assertFalse(
            AutoConnectPolicy.shouldRelaunchConnectionJob(
                Source.gatt_notify, false, "AA:BB:CC:DD:EE:FF", true,
            ),
        )
        assertFalse(
            AutoConnectPolicy.shouldRelaunchConnectionJob(
                Source.gatt_notify, true, null, true,
            ),
        )
        assertFalse(
            AutoConnectPolicy.shouldRelaunchConnectionJob(
                Source.gatt_notify, true, "AA:BB:CC:DD:EE:FF", false,
            ),
        )
        assertFalse(
            AutoConnectPolicy.shouldRelaunchConnectionJob(
                Source.advertisement, true, "AA:BB:CC:DD:EE:FF", true,
            ),
        )
    }
}
