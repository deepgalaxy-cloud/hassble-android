package dev.eigger.hassble.ble

import dev.eigger.hassble.config.TuyaBleV4Config
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking

class TuyaBleV4CodecTest {
    @Test
    fun `PAIR is sent only when configured and device is unbound`() {
        assertTrue(TuyaBleV4Codec.shouldSendPair(configured = true, boundFlag = 0))
        assertFalse(TuyaBleV4Codec.shouldSendPair(configured = true, boundFlag = 1))
        assertFalse(TuyaBleV4Codec.shouldSendPair(configured = false, boundFlag = 0))
    }

    @Test
    fun `login key is md5 of first six local key characters`() {
        assertEquals(
            "e10adc3949ba59abbe56e057f20f883e",
            TuyaBleV4Codec.deriveLoginKey("1234567890123456").toHex(),
        )
    }

    @Test
    fun `session key uses six random bytes from device info`() {
        val localKey = "1234567890123456"
        val random = byteArrayOf(0, 1, 2, 3, 4, 5)
        val expected = MessageDigest.getInstance("MD5").digest(
            "123456".toByteArray(Charsets.US_ASCII) + random,
        )
        assertArrayEquals(expected, TuyaBleV4Codec.deriveSessionKey(localKey, random))
    }

    @Test
    fun `device info request uses login security and exactly two data bytes`() {
        val key = TuyaBleV4Codec.deriveLoginKey("1234567890123456")
        val fragments = TuyaBleV4Codec.buildDeviceInfoPackets(key, sendSequence = 1)
        val envelope = reassemble(fragments)
        val frame = TuyaBleV4Codec.decryptEnvelope(envelope, key, null)

        assertEquals(TuyaBleV4Codec.CMD_DEVICE_INFO, frame.command)
        assertEquals(0x00000014, (frame.data[0].toInt() shl 8) or (frame.data[1].toInt() and 0xFF))
        assertEquals(2, frame.data.size)
    }

    @Test
    fun `fragment assembler reconstructs packets in sequence`() {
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
    fun `pair payload has uuid then six key bytes then device id and padding`() {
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
    fun `crc16 modbus known check value`() {
        assertEquals(0x4B37, TuyaBleV4Codec.crc16Modbus("123456789".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `v4 datapoint report parses moisture temperature and battery`() {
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
    fun `legacy v4 device report parses one-byte KLV lengths`() {
        val data = byteArrayOf(
            3, 2, 4, 0, 0, 0, 62,       // DP 3 VALUE = 62
            5, 2, 4, 0, 0, 1, 23,       // DP 5 VALUE = 279
            15, 1, 1, 1,                // DP 15 BOOL = true
        )
        val parsed = TuyaBleV4Codec.parseLegacyDpReport(
            TuyaBleV4Codec.CMD_DP_REPORT_V3,
            data,
        )
        assertEquals(62L, parsed[3]!!.value)
        assertEquals(279L, parsed[5]!!.value)
        assertEquals(true, parsed[15]!!.value)
    }

    @Test
    fun `signed legacy Tuya report skips its sequence and flags header`() {
        val data = byteArrayOf(
            0, 7, 1,                     // sequence + flags
            5, 2, 2, 0xFF.toByte(), 0xF6.toByte(),
        )
        val parsed = TuyaBleV4Codec.parseLegacyDpReport(
            TuyaBleV4Codec.CMD_DP_REPORT_SIGNED_V3,
            data,
        )
        assertEquals(-10L, parsed[5]!!.value)
    }

    @Test
    fun `Tuya BLE polling defaults allow twenty seconds for responses and reports`() {
        val config = TuyaBleV4Config(localKey = "1234567890123456")
        assertEquals("300s", config.interval)
        assertEquals("20s", config.responseTimeout)
        assertEquals("20s", config.reportTimeout)
    }

    @Test
    fun `v4 timestamp report skips thirteen-byte millisecond timestamp`() {
        val data = byteArrayOf(
            0, 0, 0, 1, 0, 0, 0,  // v4 report header
            0,                     // MS_STRING timestamp type
            *"1600777955000".toByteArray(Charsets.US_ASCII),
            3, 2, 0, 4, 0, 0, 0, 62,
        )
        val parsed = TuyaBleV4Codec.parseDpReport(
            TuyaBleV4Codec.CMD_DP_REPORT_TIME_V4,
            data,
        )
        assertEquals(62L, parsed[3]!!.value)
    }

    @Test
    fun `v4 timestamp report skips four-byte unix timestamp`() {
        val data = byteArrayOf(
            0, 0, 0, 1, 0, 0, 0,  // v4 report header
            1,                     // UNIX_TIMESTAMP type
            0x5F, 0x69, 0xEE.toByte(), 0xE3.toByte(),
            3, 2, 0, 4, 0, 0, 0, 62,
        )
        val parsed = TuyaBleV4Codec.parseDpReport(
            TuyaBleV4Codec.CMD_DP_REPORT_TIME_V4,
            data,
        )
        assertEquals(62L, parsed[3]!!.value)
    }

    @Test
    fun `v4 DP acknowledgement echoes seven-byte header and success status`() {
        val reportHeader = byteArrayOf(0, 0, 0, 1, 2, 0, 3)
        val ack = TuyaBleV4Codec.buildDpReportAck(
            TuyaBleV4Codec.CMD_DP_REPORT_V4,
            reportHeader + byteArrayOf(3, 2, 0, 1, 62),
        )
        assertArrayEquals(reportHeader + byteArrayOf(0), ack)
    }

    @Test
    fun `v4 DP acknowledgement is omitted when report requests no response`() {
        val reportHeader = byteArrayOf(0, 0, 0, 1, 2, 0x80.toByte(), 3)
        assertEquals(
            null,
            TuyaBleV4Codec.buildDpReportAck(
                TuyaBleV4Codec.CMD_DP_REPORT_V4,
                reportHeader + byteArrayOf(3, 2, 0, 1, 62),
            ),
        )
    }

    @Test
    fun `legacy DP acknowledgements contain success status and signed header`() {
        assertArrayEquals(
            byteArrayOf(0),
            TuyaBleV4Codec.buildDpReportAck(
                TuyaBleV4Codec.CMD_DP_REPORT_V3,
                byteArrayOf(3, 2, 1, 62),
            ),
        )
        assertArrayEquals(
            byteArrayOf(0, 7, 1, 0),
            TuyaBleV4Codec.buildDpReportAck(
                TuyaBleV4Codec.CMD_DP_REPORT_SIGNED_V3,
                byteArrayOf(0, 7, 1, 5, 2, 1, 62),
            ),
        )
    }

    @Test
    fun `negative signed value datapoint is preserved`() {
        val data = byteArrayOf(
            0, 0, 0, 1, 0, 0, 0,
            5, 2, 0, 2, 0xFF.toByte(), 0xF6.toByte(),
        )
        val parsed = TuyaBleV4Codec.parseDpReport(TuyaBleV4Codec.CMD_DP_REPORT_V4, data)
        assertEquals(-10L, parsed[5]!!.value)
    }

    @Test
    fun `client skips PAIR for an already bound device and queries state`() = runBlocking {
        val config = TuyaBleV4Config(
            localKey = "1234567890123456",
            uuid = "abcdefghijklmnop",
            pair = true,
        )
        val sessionRandom = byteArrayOf(10, 11, 12, 13, 14, 15)
        val loginKey = TuyaBleV4Codec.deriveLoginKey(config.localKey)
        val sessionKey = TuyaBleV4Codec.deriveSessionKey(config.localKey, sessionRandom)
        val fake = TuyaFakeSession(loginKey, sessionKey, sessionRandom)

        val values = TuyaBleV4Client().read(
            session = fake,
            config = config,
            responseTimeoutMs = 1_000,
            reportTimeoutMs = 100,
        )

        assertEquals(62L, values[3])
        assertEquals(listOf(0x0000, 0x0003, 0x8006), fake.seenCommands)
        assertEquals(listOf(0x41, 0x42, 0x43), fake.outgoingFrameHeaders)
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 1, 0, 0, 0, 0),
            fake.dpReportAcknowledgements.single(),
        )
    }

    @Test
    fun `client sends PAIR for an unbound device before querying state`() = runBlocking {
        val config = TuyaBleV4Config(
            localKey = "1234567890123456",
            uuid = "abcdefghijklmnop",
            deviceId = "1234567890ABCDEF",
            pair = true,
        )
        val sessionRandom = byteArrayOf(10, 11, 12, 13, 14, 15)
        val loginKey = TuyaBleV4Codec.deriveLoginKey(config.localKey)
        val sessionKey = TuyaBleV4Codec.deriveSessionKey(config.localKey, sessionRandom)
        val fake = TuyaFakeSession(
            loginKey,
            sessionKey,
            sessionRandom,
            boundFlag = 0,
            pairResult = 0,
        )

        val values = TuyaBleV4Client().read(
            session = fake,
            config = config,
            responseTimeoutMs = 1_000,
            reportTimeoutMs = 100,
        )

        assertEquals(62L, values[3])
        assertEquals(listOf(0x0000, 0x0001, 0x0003, 0x8006), fake.seenCommands)
    }

    @Test
    fun `device info timeout becomes a failed poll instead of cancelling the BLE service`() = runBlocking {
        val config = TuyaBleV4Config(
            localKey = "1234567890123456",
            pair = false,
        )
        val sessionRandom = byteArrayOf(10, 11, 12, 13, 14, 15)
        val loginKey = TuyaBleV4Codec.deriveLoginKey(config.localKey)
        val sessionKey = TuyaBleV4Codec.deriveSessionKey(config.localKey, sessionRandom)
        val fake = TuyaFakeSession(
            loginKey,
            sessionKey,
            sessionRandom,
            respondToDeviceInfo = false,
        )

        var failure: Throwable? = null
        try {
            TuyaBleV4Client().read(
                session = fake,
                config = config,
                responseTimeoutMs = 50,
                reportTimeoutMs = 100,
            )
        } catch (e: Throwable) {
            failure = e
        }

        assertTrue("A missing DEVICE_INFO response must fail the poll", failure is IllegalStateException)
        assertTrue(
            "The timeout must be reported as a protocol error, not service cancellation",
            failure?.message?.contains("Timed out waiting for Tuya response") == true,
        )
        assertEquals(listOf(TuyaBleV4Codec.CMD_DEVICE_INFO), fake.seenCommands)
    }

    @Test
    fun `client waits for notification subscription before first Tuya write`() = runBlocking {
        val config = TuyaBleV4Config(
            localKey = "1234567890123456",
            uuid = "abcdefghijklmnop",
            pair = true,
        )
        val sessionRandom = byteArrayOf(10, 11, 12, 13, 14, 15)
        val loginKey = TuyaBleV4Codec.deriveLoginKey(config.localKey)
        val sessionKey = TuyaBleV4Codec.deriveSessionKey(config.localKey, sessionRandom)
        val setupStarted = CompletableDeferred<Unit>()
        val enableNotifications = CompletableDeferred<Unit>()
        val fake = TuyaFakeSession(
            loginKey,
            sessionKey,
            sessionRandom,
            notificationSetupGate = enableNotifications,
            notificationSetupStarted = setupStarted,
        )

        val result = async {
            TuyaBleV4Client().read(
                session = fake,
                config = config,
                responseTimeoutMs = 1_000,
                reportTimeoutMs = 100,
            )
        }

        setupStarted.await()
        assertTrue("DEVICE_INFO must not be sent before CCCD setup completes", fake.seenCommands.isEmpty())
        enableNotifications.complete(Unit)

        val values = result.await()
        assertEquals(62L, values[3])
        assertEquals(0x0000, fake.seenCommands.first())
    }

    @Test
    fun `client retries state query when first query produces no datapoint report`() = runBlocking {
        val config = TuyaBleV4Config(
            localKey = "1234567890123456",
            uuid = "abcdefghijklmnop",
            pair = true,
        )
        val sessionRandom = byteArrayOf(10, 11, 12, 13, 14, 15)
        val loginKey = TuyaBleV4Codec.deriveLoginKey(config.localKey)
        val sessionKey = TuyaBleV4Codec.deriveSessionKey(config.localKey, sessionRandom)
        val fake = TuyaFakeSession(loginKey, sessionKey, sessionRandom, stateQueryReportAfter = 2)

        val values = TuyaBleV4Client().read(
            session = fake,
            config = config,
            responseTimeoutMs = 1_000,
            reportTimeoutMs = 5_500,
        )

        assertEquals(62L, values[3])
        assertEquals(listOf(0x0000, 0x0003, 0x0003, 0x8006), fake.seenCommands)
    }

    private class TuyaFakeSession(
        private val loginKey: ByteArray,
        private val sessionKey: ByteArray,
        private val sessionRandom: ByteArray,
        private val stateQueryReportAfter: Int = 1,
        private val respondToDeviceInfo: Boolean = true,
        private val boundFlag: Int = 1,
        private val pairResult: Int = 2,
        private val notificationSetupGate: CompletableDeferred<Unit>? = null,
        private val notificationSetupStarted: CompletableDeferred<Unit>? = null,
    ) : GattPollSession {
        private val notifications = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
        private val assembler = TuyaBleV4Codec.FragmentAssembler()
        private var notificationSetupComplete = false
        val seenCommands = mutableListOf<Int>()
        val outgoingFrameHeaders = mutableListOf<Int>()
        val dpReportAcknowledgements = mutableListOf<ByteArray>()

        override suspend fun notifications(): Flow<ByteArray> {
            notificationSetupStarted?.complete(Unit)
            notificationSetupGate?.await()
            notificationSetupComplete = true
            return notifications
        }

        override suspend fun write(bytes: ByteArray, withResponse: Boolean) {
            check(notificationSetupComplete) { "GATT write happened before notification subscription completed" }
            if (bytes.isNotEmpty() && bytes[0].toInt() == 0 && bytes.size >= 3) {
                outgoingFrameHeaders += bytes[2].toInt() and 0xFF
            }
            val envelope = assembler.add(bytes) ?: return
            val frame = TuyaBleV4Codec.decryptEnvelope(envelope, loginKey, sessionKey)
            seenCommands += frame.command
            val (command, responseData, key, flag) = when (frame.command) {
                TuyaBleV4Codec.CMD_DEVICE_INFO -> {
                    if (!respondToDeviceInfo) return
                    val data = ByteArray(96).apply {
                        this[2] = 4
                        this[3] = 2
                        this[5] = boundFlag.toByte()
                        sessionRandom.copyInto(this, 6)
                    }
                    Quad(frame.command, data, loginKey, TuyaBleV4Codec.SECURITY_LOGIN_KEY)
                }
                TuyaBleV4Codec.CMD_PAIR ->
                    Quad(frame.command, byteArrayOf(pairResult.toByte()), sessionKey, TuyaBleV4Codec.SECURITY_SESSION_KEY)
                TuyaBleV4Codec.CMD_STATE_QUERY -> {
                    val queryCount = seenCommands.count { it == TuyaBleV4Codec.CMD_STATE_QUERY }
                    if (queryCount < stateQueryReportAfter) return
                    val report = byteArrayOf(
                        0, 0, 0, 1, 0, 0, 0,
                        3, 2, 0, 4, 0, 0, 0, 62,
                    )
                    Quad(TuyaBleV4Codec.CMD_DP_REPORT_V4, report, sessionKey, TuyaBleV4Codec.SECURITY_SESSION_KEY)
                }
                TuyaBleV4Codec.CMD_DP_REPORT_V4 -> {
                    dpReportAcknowledgements += frame.data
                    return
                }
                else -> return
            }
            val packets = TuyaBleV4Codec.buildCommandPackets(
                command = command,
                data = responseData,
                key = key,
                securityFlag = flag,
                sendSequence = 100L + seenCommands.size,
                ackSequence = frame.sendSequence,
            )
            packets.forEach { notifications.emit(it) }
        }

        override fun close() = Unit

        private data class Quad(
            val command: Int,
            val data: ByteArray,
            val key: ByteArray,
            val flag: Int,
        )
    }

    private fun reassemble(packets: List<ByteArray>): ByteArray {
        val assembler = TuyaBleV4Codec.FragmentAssembler()
        var result: ByteArray? = null
        packets.forEach { result = assembler.add(it) ?: result }
        return requireNotNull(result) { "test frame did not fully reassemble" }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}
