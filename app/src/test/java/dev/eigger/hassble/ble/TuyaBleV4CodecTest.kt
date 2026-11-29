package dev.eigger.hassble.ble

import dev.eigger.hassble.config.TuyaBleV4Config
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class TuyaBleV4CodecTest {
    @Test
    fun \`login key is md5 of first six local key characters\`() {
        assertEquals(
            "e10adc3949ba59abbe56e057f20f883e",
            TuyaBleV4Codec.deriveLoginKey("1234567890123456").toHex(),
        )
    }

    @Test
    fun \`session key uses six random bytes from device info\`() {
        val localKey = "1234567890123456"
        val random = byteArrayOf(0, 1, 2, 3, 4, 5)
        val expected = MessageDigest.getInstance("MD5").digest(
            "123456".toByteArray(Charsets.US_ASCII) + random,
        )
        assertArrayEquals(expected, TuyaBleV4Codec.deriveSessionKey(localKey, random))
    }

    @Test
    fun \`device info request uses login security and exactly two data bytes\`() {
        val key = TuyaBleV4Codec.deriveLoginKey("1234567890123456")
        val fragments = TuyaBleV4Codec.buildDeviceInfoPackets(key, sendSequence = 1)
        val envelope = reassemble(fragments)
        val frame = TuyaBleV4Codec.decryptEnvelope(envelope, key, null)

        assertEquals(TuyaBleV4Codec.CMD_DEVICE_INFO, frame.command)
        assertEquals(0x00000014, (frame.data[0].toInt() shl 8) or (frame.data[1].toInt() and 0xFF))
        assertEquals(2, frame.data.size)
    }

    @Test
    fun \`fragment assembler reconstructs packets in sequence\`() {
        val key = TuyaBleV4Codec.deriveLoginKey("1234567890123456")
        val packets = TuyaBleV4Codec.buildCommandPackets(
            command = TuyaBleV4Codec.CMD_STATE_QUERY,
            data = ByteArray(0),
            key = key,
            securityFlag = TuyaBleV4Codec.SECURITY_SESSION_KEY,
            sendSequence = 1,
            attPayload = 20,
        )
        assertTrue(packets.size > 1)
        assertNotNull(reassemble(packets))
    }

    @Test
    fun \`pair payload has uuid then six key bytes then device id and padding\`() {
        val config = TuyaBleV4Config(
            localKey = "1234567890123456",
            uuid = "abcdefghijklmnop",
            deviceId = "1234567890ABCDEF",
        )
        val payload = TuyaBleV4Codec.buildPairPayload(config)
        assertEquals(44, payload.size)
        assertEquals("abcdefghijklmnop", String(payload.copyOfRange(0, 16), Charsets.US_ASCII))
        assertEquals("123456", String(payload.copyOfRange(16, 22), Charsets.US_ASCII))
        assertEquals("1234567890ABCDEF", String(payload.copyOfRange(22, 38), Charsets.US_ASCII))
        assertArrayEquals(ByteArray(6), payload.copyOfRange(38, 44))
    }

    @Test
    fun \`crc16 modbus known check value\`() {
        assertEquals(0x4B37, TuyaBleV4Codec.crc16Modbus("123456789".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun \`v4 datapoint report parses moisture temperature and battery\`() {
        val data = byteArrayOf(
            0, 0, 0, 1, 0, 0, 0, // v4 report header
            3, 2, 0, 4, 0, 0, 0, 62, // DP 3 VALUE = 62
            5, 2, 0, 4, 0, 0, 1, 23, // DP 5 VALUE = 279
            15, 2, 0, 1, 100, // DP 15 VALUE = 100
        )
        val parsed = TuyaBleV4Codec.parseDpReport(TuyaBleV4Codec.CMD_DP_REPORT_V4, data)
        assertEquals(62L, parsed[3]!!.value)
        assertEquals(279L, parsed[5]!!.value)
        assertEquals(100L, parsed[15]!!.value)
    }

    @Test
    fun \`negative signed value datapoint is preserved\`() {
        val data = byteArrayOf(
            0, 0, 0, 1, 0, 0, 0,
            5, 2, 0, 2, 0xFF.toByte(), 0xF6.toByte(),
        )
        val parsed = TuyaBleV4Codec.parseDpReport(TuyaBleV4Codec.CMD_DP_REPORT_V4, data)
        assertEquals(-10L, parsed[5]!!.value)
    }

    private fun reassemble(packets: List<ByteArray>): ByteArray {
        val assembler = TuyaBleV4Codec.FragmentAssembler()
        var result: ByteArray? = null
        packets.forEach { result = assembler.add(it) ?: result }
        return requireNotNull(result) { "test frame did not fully reassemble" }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}
