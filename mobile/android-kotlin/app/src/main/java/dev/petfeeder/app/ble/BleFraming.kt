// BLE message framing (docs/protocol.md §4). Pure Kotlin so it is unit-tested on the JVM.
package dev.petfeeder.app.ble

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

object FeederUuids {
    private fun u(short: String) = UUID.fromString("7a1e0000-5e3d-4c7a-9b1f-feed0000$short")
    val SERVICE: UUID = u("0001")
    val STATUS: UUID = u("0002")
    val COMMAND: UUID = u("0003")
    val EVENT: UUID = u("0004")
    val CONFIG: UUID = u("0005")
    val WIFI: UUID = u("0006")
    val LOGS: UUID = u("0007")
    val TIME: UUID = u("0008")
    val OTA_SERVICE: UUID = u("0101")
    val OTA_CTRL: UUID = u("0102")
    val OTA_DATA: UUID = u("0103")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
}

object BleFraming {
    /** ATT write/notify header: 1 opcode + 2 handle bytes. */
    private const val ATT_HEADER = 3
    /** The firmware refuses reassembled messages larger than this. */
    const val MAX_MESSAGE = 4096

    /** Splits a JSON message into `[flags][payload]` chunks that fit one ATT write at this MTU. */
    fun split(message: ByteArray, mtu: Int): List<ByteArray> {
        require(message.size <= MAX_MESSAGE) { "message ${message.size} B > $MAX_MESSAGE B" }
        val payload = maxOf(1, mtu - ATT_HEADER - 1)  // MTU 23 → 19 B payload + 1 flags byte = 20 B
        if (message.isEmpty()) return listOf(byteArrayOf(0))
        return (message.indices step payload).map { off ->
            val n = minOf(payload, message.size - off)
            val more = off + n < message.size
            ByteArray(n + 1).also {
                it[0] = if (more) 1 else 0
                message.copyInto(it, 1, off, off + n)
            }
        }
    }

    /** `[uint32 offset LE][bytes]` for the ota_data characteristic. */
    fun otaPacket(offset: Int, data: ByteArray, from: Int, len: Int): ByteArray =
        ByteBuffer.allocate(4 + len).order(ByteOrder.LITTLE_ENDIAN).putInt(offset).put(data, from, len).array()

    /** Largest ota_data payload at this MTU (one write without response, minus the 4-byte offset). */
    fun otaChunk(mtu: Int) = maxOf(1, mtu - ATT_HEADER - 4)
}

/** Joins chunked notifications back into one message. Device notifications always carry the flags byte. */
class Reassembler {
    private val buf = ByteArrayOutputStream()
    private var discarding = false

    /**
     * Returns the complete message when the last chunk arrives, otherwise null.
     * An oversized message is dropped up to and including its last chunk, so its tail is not
     * mistaken for the start of the next message.
     */
    fun feed(chunk: ByteArray): String? {
        if (chunk.isEmpty()) return null
        val last = chunk[0].toInt() and 1 == 0
        if (!discarding) buf.write(chunk, 1, chunk.size - 1)
        if (buf.size() > BleFraming.MAX_MESSAGE) {
            buf.reset()
            discarding = true
        }
        if (!last) return null
        if (discarding) {
            discarding = false
            return null
        }
        return String(buf.toByteArray(), Charsets.UTF_8).also { buf.reset() }  // toString(Charset) needs API 33
    }

    fun reset() {
        buf.reset()
        discarding = false
    }
}

/** Collects the logs characteristic stream: `[flags][N × 16-byte records]` …, ended by `[0x00]`. */
class LogStream {
    private val buf = ByteArrayOutputStream()
    var done = false
        private set

    fun feed(chunk: ByteArray) {
        if (chunk.isEmpty() || done) return
        buf.write(chunk, 1, chunk.size - 1)
        if (chunk[0].toInt() and 1 == 0) done = true
    }

    fun bytes(): ByteArray = buf.toByteArray()
}
