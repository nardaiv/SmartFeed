// Decoder for the firmware's 16-byte raw log records (plan.md §6.4, frontend/src/lib/logs.ts):
//   uint32 ts | int32 bowl_mg | uint16 hopper_mm | uint16 vbat_mv | uint8 type | uint8 flags | uint16 crc16
package dev.petfeeder.app.core

import dev.petfeeder.app.model.LogRecord
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

object LogCodec {
    const val RECORD_SIZE = 16
    private val TYPES = listOf("sample", "feed", "event")

    /** CRC-16/CCITT-FALSE, same as storage::crc16 in the firmware. */
    fun crc16(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): Int {
        var crc = 0xFFFF
        for (i in from until to) {
            crc = crc xor ((bytes[i].toInt() and 0xFF) shl 8)
            repeat(8) { crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF }
        }
        return crc
    }

    /** Decodes whole records; records with a bad CRC (torn writes after power loss) are skipped. */
    fun decode(bytes: ByteArray): List<LogRecord> {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = ArrayList<LogRecord>(bytes.size / RECORD_SIZE)
        var off = 0
        while (off + RECORD_SIZE <= bytes.size) {
            val crc = buf.getShort(off + 14).toInt() and 0xFFFF
            if (crc16(bytes, off, off + 14) == crc) {
                val flags = bytes[off + 13].toInt() and 0xFF
                out += LogRecord(
                    ts = buf.getInt(off).toLong() and 0xFFFFFFFFL,
                    bowlG = buf.getInt(off + 4) / 1000.0,
                    hopperMm = buf.getShort(off + 8).toInt() and 0xFFFF,
                    vbatMv = buf.getShort(off + 10).toInt() and 0xFFFF,
                    type = TYPES.getOrElse(bytes[off + 12].toInt() and 0xFF) { "sample" },
                    unsynced = flags and 1 != 0,
                    eco = flags and 2 != 0,
                )
            }
            off += RECORD_SIZE
        }
        return out
    }

    /** Encoder: used by tests and the demo data source. */
    fun encode(r: LogRecord): ByteArray {
        val b = ByteBuffer.allocate(RECORD_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(r.ts.toInt())
        b.putInt((r.bowlG * 1000).roundToInt())
        b.putShort(r.hopperMm.toShort())
        b.putShort(r.vbatMv.toShort())
        b.put(TYPES.indexOf(r.type).coerceAtLeast(0).toByte())
        b.put(((if (r.unsynced) 1 else 0) or (if (r.eco) 2 else 0)).toByte())
        val bytes = b.array()
        val crc = crc16(bytes, 0, 14)
        bytes[14] = (crc and 0xFF).toByte()
        bytes[15] = (crc ushr 8).toByte()
        return bytes
    }
}
