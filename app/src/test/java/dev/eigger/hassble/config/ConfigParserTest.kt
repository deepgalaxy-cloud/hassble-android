package dev.eigger.hassble.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class ConfigParserTest {
    @Test
    fun `address independent profile keeps its shared identity on export and import`() {
        val parser = ConfigParser(ObdPresetStore(emptyMap()))
        val config = parser.parseYaml("""
            devices:
              - id: hc0102_soil
                name: Soil
                source: advertisement
                instance_mode: shared
                match:
                  manufacturer_id: 2000
                  manufacturer_hex_exact: "00000100aabbccddeeff00112233445566778899"
                  service_data_uuid: "FD50"
                  name_prefix: "TY"
        """.trimIndent())
        val device = parser.parseYaml(ConfigYamlWriter.encode(config)).devices.single()
        assertEquals(AdvertisementInstanceMode.shared, device.instanceMode)
        assertEquals(null, device.match?.mac)
        assertEquals("00000100aabbccddeeff00112233445566778899", device.match?.manufacturerHexExact)
    }


    @Test
    fun `parses local YAML and expands bundled preset references`() {
        val yaml = """
            version: 1
            devices:
              - id: local_test
                name: Local test sensor
                source: advertisement
                match:
                  mac: "AA:BB:CC:DD:EE:FF"
                sensors:
                  - key: temperature
                    platform: sensor
                    unit: "C"
                    source_field: manufacturer_data
                    decode:
                      offset: 0
                      length: 1
                      type: uint8
        """.trimIndent()

        val parsed = ConfigParser(ObdPresetStore(emptyMap())).parseYaml(yaml)

        assertEquals("local_test", parsed.devices.single().id)
        assertEquals("AA:BB:CC:DD:EE:FF", parsed.devices.single().match?.mac)
        assertNotNull(parsed.devices.single().sensors.single().decode)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects empty local YAML`() {
        ConfigParser(ObdPresetStore(emptyMap())).parseYaml("  ")
    }
}
