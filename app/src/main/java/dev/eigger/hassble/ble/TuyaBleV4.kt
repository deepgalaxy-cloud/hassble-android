package dev.eigger.hassble.ble

import dev.eigger.hassble.config.TuyaBleV4Config
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Calendar
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class TuyaBleDataPoint(val type: Int, val value: Any)

data class TuyaBleFrame(
    val sendSequence: Long,
    val ackSequence: Long,
    val command: Int,
    val data: ByteArray,
)

/**
 * Tuya BLE 4.2 transport codec for FD50 / 07D0 devices.
 *
 * Wire layout is based on Tuya's public BLE SDK:
 * fragment varints + 0x40/version byte, security flag + random IV + AES-CBC,
 * big-endian frame header and MODBUS CRC16.
 */
object TuyaBleV4Codec {
    const val SERVICE_UUID = "0000FD50-0000-1000-8000-00805F9B34FB"
    const val WRITE_UUID = "00000001-0000-1001-8001-00805F9B07D0"
    const val NOTIFY_UUID = "00000002-0000-1001-8001-00805F9B07D0"

    const val CMD_DEVICE_INFO = 0x0000
    const val CMD_PAIR = 0x0001
    const val CMD_STATE_QUERY = 0x0003

    const val CMD_DP_REPORT_V3 = 0x8001
    const val CMD_DP_REPORT_TIME_V3 = 0x8003
    const val CMD_DP_REPORT_SIGNED_V3 = 0x8004
    const val CMD_DP_REPORT_SIGNED_TIME_V3 = 0x8005
    const val CMD_DP_REPORT_V4 = 0x8006
    const val CMD_DP_REPORT_TIME_V4 = 0x8007
    const val CMD_TIME1_REQUEST = 0x8011
    const val CMD_TIME2_REQUEST = 0x8012

    const val SECURITY_LOGIN_KEY = 0x04
    const val SECURITY_SESSION_KEY = 0x05
    const val PROTOCOL_VERSION = 0x04
    const val DEFAULT_ATT_PAYLOAD = 20

    private const val AES_BLOCK = 16
    private val secureRandom = SecureRandom()

    fun deriveLoginKey(localKey: String): ByteArray {
        require(localKey.length == 16) { "Tuya local_key must be 16 characters" }
        return md5(localKey.substring(0, 6).toByteArray(Charsets.US_ASCII))
    }

    fun deriveSessionKey(localKey: String, deviceRandom: ByteArray): ByteArray {
        require(localKey.length == 16) { "Tuya local_key must be 16 characters" }
        require(deviceRandom.size == 6) { "Tuya DEVICE_INFO random must be 6 bytes" }
        val firstSix = localKey.substring(0, 6).toByteArray(Charsets.US_ASCII)
        return md5(firstSix + deviceRandom)
    }

    fun buildPairPayload(config: TuyaBleV4Config): ByteArray {
        val uuid = requireNotNull(config.uuid) { "tuya_ble_v4.uuid is required when pair=true" }
        val deviceId = config.deviceId.orEmpty()
        val uuidBytes = uuid.toByteArray(Charsets.US_ASCII)
        val keyBytes = config.localKey.substring(0, 6).toByteArray(Charsets.US_ASCII)
        val deviceIdBytes = deviceId.toByteArray(Charsets.US_ASCII)
        require(uuidBytes.size == 16) { "tuya_ble_v4.uuid must be exactly 16 ASCII bytes" }
        require(deviceIdBytes.size <= 22) { "tuya_ble_v4.device_id must be at most 22 ASCII bytes" }
        // The device checks the first 16 bytes (UUID) for an already-bound device;
        // trailing bytes form its 22-byte virtual-ID field and are ignored when bound.
        val result = uuidBytes + keyBytes + deviceIdBytes
        require(result.size <= 44)
        return result.copyOf(44)
    }

    fun buildDeviceInfoPackets(
        loginKey: ByteArray,
        sendSequence: Long,
        preferredDataLength: Int = DEFAULT_ATT_PAYLOAD,
        attPayload: Int = DEFAULT_ATT_PAYLOAD,
    ): List<ByteArray> {
        require(preferredDataLength in 1..0xFFFF)
        val data = byteArrayOf((preferredDataLength ushr 8).toByte(), preferredDataLength.toByte())
        return buildCommandPackets(
            command = CMD_DEVICE_INFO,
            data = data,
            key = loginKey,
            securityFlag = SECURITY_LOGIN_KEY,
            sendSequence = sendSequence,
            attPayload = attPayload,
        )
    }

    fun buildCommandPackets(
        command: Int,
        data: ByteArray,
        key: ByteArray,
        securityFlag: Int,
        sendSequence: Long,
        ackSequence: Long = 0,
        attPayload: Int = DEFAULT_ATT_PAYLOAD,
        frameSequence: Int = 0,
    ): List<ByteArray> {
        require(frameSequence in 0..0x0F)
        require(command in 0..0xFFFF)
        require(data.size <= 0xFFFF)
        require(key.size == AES_BLOCK)
        require(securityFlag in 0..0xFF)
        require(sendSequence in 0..0xFFFF_FFFFL)
        require(ackSequence in 0..0xFFFF_FFFFL)
        require(attPayload >= 5)

        val plainWithoutCrc = ByteBuffer.allocate(12 + data.size).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(sendSequence.toInt())
            putInt(ackSequence.toInt())
            putShort(command.toShort())
            putShort(data.size.toShort())
            put(data)
        }.array()
        val crc = crc16Modbus(plainWithoutCrc)
        val plainFrame = plainWithoutCrc + byteArrayOf((crc ushr 8).toByte(), crc.toByte())
        val padded = zeroPad(plainFrame)

        val iv = ByteArray(AES_BLOCK).also(secureRandom::nextBytes)
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val envelope = byteArrayOf(securityFlag.toByte()) + iv + cipher.doFinal(padded)

        return fragment(envelope, attPayload, frameSequence)
    }

    fun decryptEnvelope(
        envelope: ByteArray,
        loginKey: ByteArray,
        sessionKey: ByteArray?,
    ): TuyaBleFrame {
        require(envelope.isNotEmpty()) { "Empty Tuya frame" }
        val securityFlag = envelope[0].toInt() and 0xFF
        if (securityFlag == 0) {
            return parsePlainFrame(envelope.copyOfRange(1, envelope.size))
        }
        require(envelope.size >= 1 + AES_BLOCK + AES_BLOCK) { "Tuya encrypted frame is too short" }
        val key = when (securityFlag) {
            SECURITY_LOGIN_KEY -> loginKey
            SECURITY_SESSION_KEY -> requireNotNull(sessionKey) { "Tuya session key not established" }
            else -> throw IllegalArgumentException("Unsupported Tuya security flag: " + securityFlag)
        }
        require(key.size == AES_BLOCK)
        val iv = envelope.copyOfRange(1, 1 + AES_BLOCK)
        val encrypted = envelope.copyOfRange(1 + AES_BLOCK, envelope.size)
        require(encrypted.isNotEmpty() && encrypted.size % AES_BLOCK == 0) {
            "Tuya encrypted payload is not a multiple of 16 bytes"
        }
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return parsePlainFrame(cipher.doFinal(encrypted))
    }

    fun parsePlainFrame(plain: ByteArray): TuyaBleFrame {
        require(plain.size >= 14) { "Tuya plaintext frame is too short" }
        val buffer = ByteBuffer.wrap(plain).order(ByteOrder.BIG_ENDIAN)
        val send = buffer.int.toLong() and 0xFFFF_FFFFL
        val ack = buffer.int.toLong() and 0xFFFF_FFFFL
        val command = buffer.short.toInt() and 0xFFFF
        val dataLength = buffer.short.toInt() and 0xFFFF
        val crcOffset = 12 + dataLength
        require(crcOffset + 2 <= plain.size) { "Tuya frame data length exceeds payload" }
        val expected = ((plain[crcOffset].toInt() and 0xFF) shl 8) or
            (plain[crcOffset + 1].toInt() and 0xFF)
        val actual = crc16Modbus(plain.copyOfRange(0, crcOffset))
        require(expected == actual) { "Tuya CRC mismatch" }
        return TuyaBleFrame(send, ack, command, plain.copyOfRange(12, crcOffset))
    }

    fun parseDpReport(command: Int, data: ByteArray): Map<Int, TuyaBleDataPoint> {
        val start = when (command) {
            CMD_DP_REPORT_V4 -> 7
            CMD_DP_REPORT_TIME_V4 -> {
                require(data.size >= 8) { "Tuya timestamped DP report header is truncated" }
                // Tuya SDK: time_type 0 = 13-byte millisecond string;
                // time_type 1 = four-byte Unix timestamp. Both follow the 7-byte DP header.
                when (data[7].toInt() and 0xFF) {
                    0 -> 21 // 7-byte report header + 1-byte type + 13-byte timestamp
                    1 -> 12 // 7-byte report header + 1-byte type + 4-byte timestamp
                    else -> throw IllegalArgumentException(
                        "Unknown Tuya v4 timestamp type " + (data[7].toInt() and 0xFF),
                    )
                }
            }
            else -> throw IllegalArgumentException("Not a Tuya v4 DP report")
        }
        require(data.size >= start) { "Tuya DP report header is truncated" }
        val result = linkedMapOf<Int, TuyaBleDataPoint>()
        var offset = start
        while (offset < data.size) {
            require(offset + 4 <= data.size) { "Incomplete Tuya DP KLV header" }
            val id = data[offset].toInt() and 0xFF
            val type = data[offset + 1].toInt() and 0xFF
            val length = ((data[offset + 2].toInt() and 0xFF) shl 8) or
                (data[offset + 3].toInt() and 0xFF)
            offset += 4
            require(type in 0..5) { "Unknown Tuya DP type " + type }
            require(offset + length <= data.size) { "Tuya DP value is truncated" }
            val raw = data.copyOfRange(offset, offset + length)
            offset += length
            val value: Any = when (type) {
                0, 5 -> raw.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
                1 -> raw.any { it.toInt() != 0 }
                2 -> {
                    require(raw.isNotEmpty() && raw.size <= 8) { "Invalid VALUE DP length" }
                    BigInteger(raw).toLong()
                }
                3 -> String(raw, Charsets.UTF_8).trimEnd('\u0000')
                4 -> {
                    require(raw.isNotEmpty() && raw.size <= 8) { "Invalid ENUM DP length" }
                    BigInteger(1, raw).toLong()
                }
                else -> error("Unsupported Tuya DP type")
            }
            result[id] = TuyaBleDataPoint(type, value)
        }
        return result
    }

    /**
     * Legacy Tuya DP notifications used by some v4.2 devices. The 0x8001/0x8003
     * variants use one-byte KLV lengths; 0x8004/0x8005 prepend sequence + flags.
     */
    fun parseLegacyDpReport(command: Int, data: ByteArray): Map<Int, TuyaBleDataPoint> {
        var offset = when (command) {
            CMD_DP_REPORT_V3 -> 0
            CMD_DP_REPORT_TIME_V3 -> skipLegacyTimestamp(data, 0)
            CMD_DP_REPORT_SIGNED_V3 -> 3
            CMD_DP_REPORT_SIGNED_TIME_V3 -> skipLegacyTimestamp(data, 3)
            else -> throw IllegalArgumentException("Not a legacy Tuya DP report")
        }
        require(offset <= data.size) { "Tuya legacy DP report header is truncated" }

        val result = linkedMapOf<Int, TuyaBleDataPoint>()
        while (offset < data.size) {
            require(offset + 3 <= data.size) { "Incomplete legacy Tuya DP KLV header" }
            val id = data[offset].toInt() and 0xFF
            val type = data[offset + 1].toInt() and 0xFF
            val length = data[offset + 2].toInt() and 0xFF
            offset += 3
            require(type in 0..5) { "Unknown legacy Tuya DP type " + type }
            require(offset + length <= data.size) { "Legacy Tuya DP value is truncated" }
            val raw = data.copyOfRange(offset, offset + length)
            offset += length
            val value: Any = when (type) {
                0, 5 -> raw.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
                1 -> raw.any { it.toInt() != 0 }
                2 -> {
                    require(raw.isNotEmpty() && raw.size <= 8) { "Invalid legacy VALUE DP length" }
                    BigInteger(raw).toLong()
                }
                3 -> String(raw, Charsets.UTF_8).trimEnd('\u0000')
                4 -> {
                    require(raw.isNotEmpty() && raw.size <= 8) { "Invalid legacy ENUM DP length" }
                    BigInteger(1, raw).toLong()
                }
                else -> error("Unsupported legacy Tuya DP type")
            }
            result[id] = TuyaBleDataPoint(type, value)
        }
        return result
    }

    private fun skipLegacyTimestamp(data: ByteArray, offset: Int): Int {
        require(offset < data.size) { "Missing legacy Tuya timestamp type" }
        val timestampType = data[offset].toInt() and 0xFF
        val end = when (timestampType) {
            0 -> offset + 14 // type byte + 13 ASCII timestamp bytes
            1 -> offset + 5  // type byte + four-byte timestamp
            else -> throw IllegalArgumentException("Unknown legacy Tuya timestamp type " + timestampType)
        }
        require(end <= data.size) { "Legacy Tuya timestamp is truncated" }
        return end
    }

    /**
     * Build the acknowledgement payload defined by Tuya's BLE SDK for device->app DP reports.
     * V4 reports require the 7-byte report header echoed back plus a one-byte status (0 = success).
     * When bit 7 of the v4 report type/ack byte is set, the device requested no response.
     */
    fun buildDpReportAck(command: Int, data: ByteArray): ByteArray? = when (command) {
        CMD_DP_REPORT_V4, CMD_DP_REPORT_TIME_V4 -> {
            require(data.size >= 7) { "Tuya v4 DP report header is truncated" }
            if ((data[5].toInt() and 0x80) != 0) {
                null
            } else {
                data.copyOfRange(0, 7) + byteArrayOf(0)
            }
        }
        CMD_DP_REPORT_V3, CMD_DP_REPORT_TIME_V3 -> byteArrayOf(0)
        CMD_DP_REPORT_SIGNED_V3, CMD_DP_REPORT_SIGNED_TIME_V3 -> {
            require(data.size >= 3) { "Signed legacy Tuya DP report header is truncated" }
            data.copyOfRange(0, 3) + byteArrayOf(0)
        }
        else -> throw IllegalArgumentException("Not a Tuya DP report")
    }

    fun crc16Modbus(data: ByteArray): Int {
        var crc = 0xFFFF
        data.forEach { byte ->
            crc = crc xor (byte.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 1) != 0) (crc ushr 1) xor 0xA001 else crc ushr 1
            }
        }
        return crc and 0xFFFF
    }

    private fun md5(bytes: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(bytes)

    private fun zeroPad(data: ByteArray): ByteArray {
        val length = ((data.size + AES_BLOCK - 1) / AES_BLOCK) * AES_BLOCK
        return ByteArray(length).also { data.copyInto(it) }
    }

    private fun fragment(envelope: ByteArray, attPayload: Int, frameSequence: Int): List<ByteArray> {
        val packets = mutableListOf<ByteArray>()
        var offset = 0
        var number = 0
        while (offset < envelope.size) {
            val header = ByteArrayOutputStream()
            writeVarint(header, number)
            if (number == 0) {
                writeVarint(header, envelope.size)
                header.write((PROTOCOL_VERSION shl 4) or (frameSequence and 0x0F))
            }
            val count = minOf(attPayload - header.size(), envelope.size - offset)
            require(count > 0) { "ATT payload too small for Tuya fragment header" }
            header.write(envelope, offset, count)
            packets += header.toByteArray()
            offset += count
            number++
        }
        return packets
    }

    private fun writeVarint(out: ByteArrayOutputStream, number: Int) {
        var value = number
        do {
            var byte = value and 0x7F
            value = value ushr 7
            if (value != 0) byte = byte or 0x80
            out.write(byte)
        } while (value != 0)
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Int, Int> {
        var value = 0
        var shift = 0
        var pos = start
        while (pos < data.size && shift <= 28) {
            val byte = data[pos++].toInt() and 0xFF
            value = value or ((byte and 0x7F) shl shift)
            if ((byte and 0x80) == 0) return value to pos
            shift += 7
        }
        throw IllegalArgumentException("Invalid Tuya fragment varint")
    }

    class FragmentAssembler {
        private var expectedLength: Int? = null
        private var nextPackageNumber = 0
        private var currentSequence = 0
        private val buffer = ByteArrayOutputStream()

        @Synchronized
        fun reset() {
            expectedLength = null
            nextPackageNumber = 0
            currentSequence = 0
            buffer.reset()
        }

        @Synchronized
        fun add(packet: ByteArray): ByteArray? {
            if (packet.isEmpty()) return null
            val (number, afterNumber) = readVarint(packet, 0)
            var offset = afterNumber
            if (number == 0) {
                val (totalLength, afterLength) = readVarint(packet, offset)
                offset = afterLength
                if (offset >= packet.size) {
                    reset()
                    return null
                }
                val versionAndSequence = packet[offset++].toInt() and 0xFF
                if ((versionAndSequence ushr 4) != PROTOCOL_VERSION || totalLength <= 0) {
                    reset()
                    return null
                }
                reset()
                expectedLength = totalLength
                currentSequence = versionAndSequence and 0x0F
                nextPackageNumber = 1
            } else {
                if (expectedLength == null || number != nextPackageNumber) {
                    reset()
                    return null
                }
                nextPackageNumber++
            }
            if (offset < packet.size) buffer.write(packet, offset, packet.size - offset)
            val expected = expectedLength ?: return null
            if (buffer.size() > expected) {
                reset()
                return null
            }
            if (buffer.size() == expected) {
                val complete = buffer.toByteArray()
                reset()
                return complete
            }
            return null
        }
    }
}

/**
 * One complete poll transaction for a Tuya BLE 4.2 device.
 * Notification collection remains alive across DEVICE_INFO, PAIR and STATE_QUERY.
 */
class TuyaBleV4Client(
    private val log: (String) -> Unit = {},
) {
    suspend fun read(
        session: GattPollSession,
        config: TuyaBleV4Config,
        responseTimeoutMs: Long,
        reportTimeoutMs: Long,
    ): Map<Int, Any> = coroutineScope {
        val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        val assembler = TuyaBleV4Codec.FragmentAssembler()
        val loginKey = TuyaBleV4Codec.deriveLoginKey(config.localKey)
        var sessionKey: ByteArray? = null
        var nextSequence = 1L

        // Enable the Android CCCD notification subscription synchronously before the
        // first Tuya command. GattPollSession.notifications() is suspend and may need
        // to write the CCCD descriptor; launching it undispatched can suspend at that
        // write while the parent continues and sends DEVICE_INFO too early. A fast
        // peripheral response can then arrive before notifications are actually enabled.
        val notificationFlow = session.notifications()
        val notifyJob = launch(start = CoroutineStart.UNDISPATCHED) {
            notificationFlow.collect { incoming.send(it) }
        }
        log("Tuya GATT notifications enabled and collector started")

        suspend fun send(
            command: Int,
            data: ByteArray,
            key: ByteArray,
            securityFlag: Int,
            ackSequence: Long = 0L,
        ): Long {
            val sequence = nextSequence++
            // Preserve the frame header used by the earlier successful handshake:
            // its 4-bit sequence follows the Tuya command sequence (first frame = 1).
            val frameSequence = sequence.toInt() and 0x0F
            val packets = TuyaBleV4Codec.buildCommandPackets(
                command = command,
                data = data,
                key = key,
                securityFlag = securityFlag,
                sendSequence = sequence,
                ackSequence = ackSequence,
                frameSequence = frameSequence,
            )
            packets.forEach { session.write(it, withResponse = false) }
            log("Tuya TX command=0x" + command.toString(16).padStart(4, '0') + " seq=" + sequence +
                " frame_seq=" + frameSequence + " fragments=" + packets.size)
            return sequence
        }

        val datapoints = linkedMapOf<Int, TuyaBleDataPoint>()
        var gotFirstReport = false

        suspend fun handleTimeRequest(frame: TuyaBleFrame) {
            val key = sessionKey
            if (key == null) {
                log("Tuya time request arrived before session key was established")
                return
            }
            val offsetHours = (TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 3_600_000).coerceIn(-12, 14)
            val data = when (frame.command) {
                TuyaBleV4Codec.CMD_TIME1_REQUEST -> {
                    System.currentTimeMillis().toString().toByteArray(Charsets.US_ASCII) +
                        byteArrayOf((offsetHours shr 8).toByte(), offsetHours.toByte())
                }
                TuyaBleV4Codec.CMD_TIME2_REQUEST -> {
                    val cal = Calendar.getInstance()
                    byteArrayOf(
                        (cal.get(Calendar.YEAR) % 100).toByte(),
                        (cal.get(Calendar.MONTH) + 1).toByte(),
                        cal.get(Calendar.DAY_OF_MONTH).toByte(),
                        cal.get(Calendar.HOUR_OF_DAY).toByte(),
                        cal.get(Calendar.MINUTE).toByte(),
                        cal.get(Calendar.SECOND).toByte(),
                        ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7).toByte(),
                        (offsetHours shr 8).toByte(),
                        offsetHours.toByte(),
                    )
                }
                else -> return
            }
            send(
                frame.command,
                data,
                key,
                TuyaBleV4Codec.SECURITY_SESSION_KEY,
                frame.sendSequence,
            )
        }

        suspend fun handleDpReport(frame: TuyaBleFrame) {
            val isV4 = frame.command == TuyaBleV4Codec.CMD_DP_REPORT_V4 ||
                frame.command == TuyaBleV4Codec.CMD_DP_REPORT_TIME_V4
            val parsed = if (isV4) {
                TuyaBleV4Codec.parseDpReport(frame.command, frame.data)
            } else {
                TuyaBleV4Codec.parseLegacyDpReport(frame.command, frame.data)
            }
            val rawPayloadHex = frame.data.joinToString("") {
                "%02X".format(it.toInt() and 0xFF)
            }
            log(
                "Tuya DP report raw command=0x" + frame.command.toString(16) +
                    " bytes=" + frame.data.size + " hex=" + rawPayloadHex,
            )
            if (parsed.isNotEmpty()) {
                datapoints.putAll(parsed)
                gotFirstReport = true
                log("Tuya DP report command=0x" + frame.command.toString(16) +
                    " ids=" + parsed.keys.sorted().joinToString(","))
                parsed.toSortedMap().forEach { (id, point) ->
                    log(
                        "Tuya DP decoded id=" + id + " type=" + point.type +
                            " value=" + point.value,
                    )
                }
            } else {
                log("Tuya DP report command=0x" + frame.command.toString(16) + " contained no datapoints")
            }

            val ackData = TuyaBleV4Codec.buildDpReportAck(frame.command, frame.data)
            if (ackData == null) {
                log("Tuya DP report requested no response; acknowledgement skipped")
                return
            }
            val key = requireNotNull(sessionKey) { "Tuya session key missing for DP acknowledgement" }
            send(
                command = frame.command,
                data = ackData,
                key = key,
                securityFlag = TuyaBleV4Codec.SECURITY_SESSION_KEY,
                ackSequence = frame.sendSequence,
            )
        }

        suspend fun handleUnsolicitedFrame(frame: TuyaBleFrame) {
            when (frame.command) {
                TuyaBleV4Codec.CMD_DP_REPORT_V3,
                TuyaBleV4Codec.CMD_DP_REPORT_TIME_V3,
                TuyaBleV4Codec.CMD_DP_REPORT_SIGNED_V3,
                TuyaBleV4Codec.CMD_DP_REPORT_SIGNED_TIME_V3,
                TuyaBleV4Codec.CMD_DP_REPORT_V4,
                TuyaBleV4Codec.CMD_DP_REPORT_TIME_V4 -> handleDpReport(frame)
                TuyaBleV4Codec.CMD_TIME1_REQUEST,
                TuyaBleV4Codec.CMD_TIME2_REQUEST -> handleTimeRequest(frame)
                TuyaBleV4Codec.CMD_STATE_QUERY -> {
                    val status = frame.data.firstOrNull()?.toInt()?.and(0xFF)
                    log("Tuya STATE_QUERY acknowledgement status=" + (status?.toString() ?: "missing"))
                }
                else -> log(
                    "Tuya RX command=0x" + frame.command.toString(16) +
                        " ack=" + frame.ackSequence + " data=" + frame.data.size + " bytes",
                )
            }
        }

        suspend fun nextFrame(): TuyaBleFrame {
            while (true) {
                val packet = incoming.receive()
                log("Tuya GATT notify len=" + packet.size + " hex=" +
                    packet.joinToString("") { "%02X".format(it.toInt() and 0xFF) })
                val envelope = try {
                    assembler.add(packet)
                } catch (e: Exception) {
                    assembler.reset()
                    log("Tuya RX fragment discarded: " + e.message)
                    null
                } ?: continue
                val frame = try {
                    TuyaBleV4Codec.decryptEnvelope(envelope, loginKey, sessionKey)
                } catch (e: Exception) {
                    log("Tuya RX discarded: " + e.message)
                    continue
                }
                return frame
            }
        }

        suspend fun awaitResponse(command: Int, requestSequence: Long): TuyaBleFrame =
            try {
                withTimeout(responseTimeoutMs) {
                    while (true) {
                        val frame = nextFrame()
                        if (frame.command == command && frame.ackSequence == requestSequence) {
                            log("Tuya RX matched command=0x" + command.toString(16).padStart(4, '0') +
                                " ack=" + frame.ackSequence + " data=" + frame.data.size + " bytes")
                            return@withTimeout frame
                        }
                        handleUnsolicitedFrame(frame)
                        log("Tuya RX unrelated command=0x" + frame.command.toString(16) +
                            " ack=" + frame.ackSequence + " while waiting for " + requestSequence)
                    }
                    error("unreachable")
                }
            } catch (e: TimeoutCancellationException) {
                // withTimeout uses CancellationException for its own deadline. Convert this
                // protocol timeout into an ordinary poll failure so the BLE loop can mark the
                // link disconnected, close the GATT session, and retry on the next poll.
                throw IllegalStateException(
                    "Timed out waiting for Tuya response command=0x" + command.toString(16).padStart(4, '0') +
                        " ack=" + requestSequence + " after " + responseTimeoutMs + "ms",
                    e,
                )
            }

        try {
            val infoSequence = send(
                command = TuyaBleV4Codec.CMD_DEVICE_INFO,
                data = byteArrayOf(
                    (config.appDataLength ushr 8).toByte(),
                    config.appDataLength.toByte(),
                ),
                key = loginKey,
                securityFlag = TuyaBleV4Codec.SECURITY_LOGIN_KEY,
            )
            val info = awaitResponse(TuyaBleV4Codec.CMD_DEVICE_INFO, infoSequence)
            require(info.data.size >= 12) {
                "Tuya DEVICE_INFO response is too short (" + info.data.size + " bytes)"
            }
            val protocolVersion = "%d.%d".format(
                info.data[2].toInt() and 0xFF,
                info.data[3].toInt() and 0xFF,
            )
            val boundFlag = info.data[5].toInt() and 0xFF
            if (config.pair && boundFlag == 0 && config.deviceId.isNullOrBlank()) {
                throw IllegalStateException(
                    "Tuya device is not bound; tuya_ble_v4.device_id (virtual ID) is required to complete PAIR safely",
                )
            }
            val deviceRandom = info.data.copyOfRange(6, 12)
            sessionKey = TuyaBleV4Codec.deriveSessionKey(config.localKey, deviceRandom)
            val deviceFlags = info.data[4].toInt() and 0xFF
            log("Tuya DEVICE_INFO ok: protocol=" + protocolVersion + " bound=" + boundFlag +
                " flags=0x" + deviceFlags.toString(16).padStart(2, '0'))

            // Tuya BLE 4.x DEVICE_INFO includes version triplets for the BLE module
            // and (when present) the external MCU. Keep this diagnostic read-only:
            // no additional BLE commands or changes to the pairing/session flow.
            if (info.data.size >= 83) {
                fun versionAt(offset: Int): String =
                    (0..2).joinToString(".") { index ->
                        (info.data[offset + index].toInt() and 0xFF).toString()
                    }
                log(
                    "Tuya DEVICE_INFO versions: BLE firmware=" + versionAt(46) +
                        ", BLE hardware=" + versionAt(49) +
                        ", external MCU firmware=" + versionAt(77) +
                        ", external MCU hardware=" + versionAt(80),
                )
            } else {
                log(
                    "Tuya DEVICE_INFO version fields unavailable: payload=" + info.data.size +
                        " bytes (requires at least 83)",
                )
            }

            // Tuya's device-side SDK expects PAIR on every authenticated session, even when bound.
            // A bound device responds with result=2 and transitions to BONDING_CONN.
            if (config.pair) {
                val pairPayload = TuyaBleV4Codec.buildPairPayload(config)
                val pairSequence = send(
                    command = TuyaBleV4Codec.CMD_PAIR,
                    data = pairPayload,
                    key = requireNotNull(sessionKey),
                    securityFlag = TuyaBleV4Codec.SECURITY_SESSION_KEY,
                )
                val pairReply = awaitResponse(TuyaBleV4Codec.CMD_PAIR, pairSequence)
                val result = pairReply.data.firstOrNull()?.toInt()?.and(0xFF)
                    ?: throw IllegalStateException("Tuya PAIR response has no result byte")
                require(result == 0 || result == 2) { "Tuya PAIR rejected with result " + result }
                log(if (result == 2) "Tuya PAIR: device already bound" else "Tuya PAIR accepted")
            }

            val queryKey = requireNotNull(sessionKey)
            suspend fun sendStateQuery(attempt: Int) {
                send(
                    command = TuyaBleV4Codec.CMD_STATE_QUERY,
                    data = byteArrayOf(),
                    key = queryKey,
                    securityFlag = TuyaBleV4Codec.SECURITY_SESSION_KEY,
                )
                log(
                    if (attempt == 1) {
                        "Tuya STATE_QUERY sent; waiting for DP reports"
                    } else {
                        "Tuya STATE_QUERY retry $attempt/4; still waiting for DP reports"
                    },
                )
            }

            // Some Tuya sensors acknowledge STATE_QUERY but fail to push their DP
            // snapshot on the first request. Re-issue this idempotent read request
            // on the same authenticated GATT session instead of waiting passively.
            val deadline = System.currentTimeMillis() + reportTimeoutMs
            val retryIntervalMs = 5_000L
            var queryAttempts = 1
            var nextQueryAt = System.currentTimeMillis() + retryIntervalMs
            sendStateQuery(queryAttempts)

            while (true) {
                val now = System.currentTimeMillis()
                val remaining = deadline - now
                if (remaining <= 0) break
                val waitMs = if (gotFirstReport) {
                    minOf(1_500L, remaining)
                } else {
                    minOf((nextQueryAt - now).coerceAtLeast(1L), remaining)
                }
                val frame = withTimeoutOrNull(waitMs) { nextFrame() }
                if (frame != null) {
                    handleUnsolicitedFrame(frame)
                    continue
                }
                if (gotFirstReport) break
                if (System.currentTimeMillis() >= nextQueryAt && queryAttempts < 4) {
                    queryAttempts++
                    sendStateQuery(queryAttempts)
                    nextQueryAt = System.currentTimeMillis() + retryIntervalMs
                    continue
                }
                if (System.currentTimeMillis() >= deadline) break
            }
            if (datapoints.isEmpty()) {
                throw IllegalStateException("Tuya STATE_QUERY returned no DP reports within " + reportTimeoutMs + "ms")
            }
            datapoints.mapValues { it.value.value }
        } finally {
            notifyJob.cancel()
            incoming.close()
        }
    }
}
