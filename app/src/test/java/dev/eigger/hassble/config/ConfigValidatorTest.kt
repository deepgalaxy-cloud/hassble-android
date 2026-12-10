package dev.eigger.hassble.config

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigValidatorTest {

    private fun fd50Config(exactLength: Int?): GatewayConfig {
        val sensor = SensorConfig(
            key = "soil_moisture",
            sourceField = SourceField.service_data,
            minLength = if (exactLength == null) 9 else null,
            length = exactLength,
            decode = DecodeConfig(offset = 0, length = 1, type = DataType.uint8),
        )
        return GatewayConfig(
            devices = listOf(
                DeviceConfig(
                    id = "hc0102_soil",
                    name = "Tuya HC010-2",
                    source = Source.advertisement,
                    match = MatchConfig(
                        mac = "DC:23:4D:E5:EF:05",
                        serviceDataUuid = "FD50",
                        namePrefix = "TY",
                    ),
                    sensors = listOf(sensor),
                ),
            ),
        )
    }

    @Test
    fun `FD50 advertisement with min_length warns that longer frames are accepted`() {
        val warnings = ConfigValidator.validate(fd50Config(exactLength = null))
        assertTrue(
            warnings.any {
                it.level == ValidationLevel.WARNING &&
                    it.sensorKey == "soil_moisture" &&
                    it.message.contains("min_length") &&
                    it.message.contains("length: 9")
            },
        )
    }

    @Test
    fun `FD50 advertisement with exact length does not show mixed frame warning`() {
        val warnings = ConfigValidator.validate(fd50Config(exactLength = 9))
        assertFalse(warnings.any { it.message.contains("FD50 service data may contain multiple frame lengths") })
    }
}
