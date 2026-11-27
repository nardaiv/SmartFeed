package dev.petfeeder.app

import dev.petfeeder.app.ble.BleFraming
import dev.petfeeder.app.ble.LogStream
import dev.petfeeder.app.ble.Reassembler
import dev.petfeeder.app.core.LogCodec
import dev.petfeeder.app.model.LogRecord
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BleFramingTest {
    private val json = """{"v":1,"name":"${"x".repeat(1200)}"}"""

    @Test fun splitsToMtuAndReassembles() {
        for (mtu in listOf(23, 185, 517)) {
            val chunks = BleFraming.split(json.toByteArray(), mtu)
            assertTrue(chunks.all { it.size <= mtu - 3 })
            assertTrue(chunks.dropLast(1).all { it[0].toInt() == 1 } && chunks.last()[0].toInt() == 0)
            val r = Reassembler()
            val out = chunks.map { r.feed(it) }
            assertTrue(out.dropLast(1).all { it == null })
            assertEquals(json, out.last())
        }
    }

    @Test fun reassemblerDropsRunawayMessages() {
        val r = Reassembler()
        repeat(20) { assertNull(r.feed(byteArrayOf(1) + ByteArray(250) { 'a'.code.toByte() })) }
        assertNull(r.feed(byteArrayOf(0) + "aa".toByteArray()))          // last chunk of the runaway: dropped
        assertEquals("{}", r.feed(byteArrayOf(0) + "{}".toByteArray()))  // the next message is clean
    }

    @Test fun logStreamEndsOnEmptyTerminator() {
        val recs = (0 until 40).map { LogRecord(1795050000L + it * 60, it.toDouble(), 100, 4000, "sample") }
        val bytes = recs.map(LogCodec::encode)
        val s = LogStream()
        bytes.chunked(31).forEach { group -> s.feed(byteArrayOf(1) + group.reduce(ByteArray::plus)) }
        assertFalse(s.done)
        s.feed(byteArrayOf(0))
        assertTrue(s.done)
        assertEquals(recs, LogCodec.decode(s.bytes()))
    }

    @Test fun otaPacketIsOffsetPlusData() {
        val data = ByteArray(700) { it.toByte() }
        val p = BleFraming.otaPacket(8192, data, 100, BleFraming.otaChunk(517))
        assertEquals(8192, ByteBuffer.wrap(p, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int)
        assertEquals(4 + 510, p.size)
        assertArrayEquals(data.copyOfRange(100, 610), p.copyOfRange(4, p.size))
    }
}
