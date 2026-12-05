package dev.petfeeder.app

import dev.petfeeder.app.core.LogCodec
import dev.petfeeder.app.core.compareSemver
import dev.petfeeder.app.model.LogRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogCodecTest {
    private val a = LogRecord(1795050060, 30.0, 102, 4100, "feed")
    private val b = LogRecord(1795050600, 24.0, 102, 4100, "sample", unsynced = true, eco = true)

    /** Same bytes as hardware/test/test_core (firmware side), so the two encoders can't drift apart. */
    @Test fun encodesTheSameBytesAsTheFirmware() = assertEquals(
        listOf(0x4C, 0x4A, 0xFE, 0x6A, 0x30, 0x75, 0x00, 0x00, 0x66, 0x00, 0x04, 0x10, 0x01, 0x00, 0x94, 0x84),
        LogCodec.encode(a).map { it.toInt() and 0xFF },
    )

    @Test fun crcMatchesCcittFalse() = assertEquals(0x29B1, LogCodec.crc16("123456789".toByteArray()))

    @Test fun roundTripsAndSkipsTornRecords() {
        val buf = LogCodec.encode(a) + LogCodec.encode(b).also { it[3] = (it[3].toInt() xor 0xFF).toByte() } + LogCodec.encode(b)
        assertEquals(listOf(a, b), LogCodec.decode(buf))
    }

    @Test fun ignoresTrailingPartialRecord() = assertEquals(listOf(a), LogCodec.decode(LogCodec.encode(a) + ByteArray(7)))

    @Test fun semverLikeTheWeb() {
        assertTrue(compareSemver("v1.2.0", "1.10.0") < 0)
        assertEquals(0, compareSemver("1.2.3", "1.2.3"))
        assertTrue(compareSemver("2.0.0", "v1.9.9") > 0)
    }
}
