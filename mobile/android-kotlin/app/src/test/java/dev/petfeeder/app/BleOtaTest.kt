package dev.petfeeder.app

import dev.petfeeder.app.ota.BleOta
import dev.petfeeder.app.ota.OtaException
import dev.petfeeder.app.ota.OtaLink
import dev.petfeeder.app.ota.OtaReply
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

/**
 * Simulated feeder with the same rules as hardware/src/services/ble_service.cpp + ota.cpp:
 * duplicates ignored, gaps answered with {op:gap,next_offset}, an ack per 8 KB window, resume on a
 * matching begin, SHA-256 checked on end. `dropRate` loses data packets; `ackDropRate` loses acks.
 */
private class FakeFeeder(val dropRate: Double = 0.0, val ackDropRate: Double = 0.0, seed: Int = 1) {
    private val rnd = Random(seed)
    var active = false
    var size = 0
    var sha = ""
    val flash = ByteArrayOutputStream()
    val queue = ArrayDeque<OtaReply>()
    var installed: ByteArray? = null
    var begins = 0
    var endJson = ""

    fun reply(op: String, ok: Boolean, err: String? = null) = OtaReply(op, ok, flash.size(), err)

    fun ctrl(json: String): OtaReply {
        val op = Regex(""""op":"(\w+)"""").find(json)!!.groupValues[1]
        return when (op) {
            "begin" -> {
                begins++
                val sz = Regex(""""size":(\d+)""").find(json)!!.groupValues[1].toInt()
                val sh = Regex(""""sha256":"(\w+)"""").find(json)!!.groupValues[1]
                if (!(active && sz == size && sh == sha)) {
                    active = true; size = sz; sha = sh; flash.reset()
                }
                reply("begin", true)
            }
            "end" -> {
                endJson = json
                active = false
                val ok = BleOta.sha256Hex(flash.toByteArray()) == sha
                if (ok) installed = flash.toByteArray()
                reply("end", ok, if (ok) null else "verify failed")
            }
            else -> { active = false; reply("abort", true) }
        }
    }

    fun data(p: ByteArray) {
        if (rnd.nextDouble() < dropRate) return
        val off = ByteBuffer.wrap(p, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (!active) return
        val before = flash.size()
        if (off != before) {
            if (off > before && rnd.nextDouble() >= ackDropRate) queue += reply("gap", false, "gap")
            return
        }
        flash.write(p, 4, p.size - 4)
        if (before / 8192 != flash.size() / 8192 && rnd.nextDouble() >= ackDropRate) queue += reply("window", true)
    }
}

private class FakeLink(val dev: FakeFeeder, override val mtu: Int = 517, val cutAfterPackets: Int = Int.MAX_VALUE) : OtaLink {
    var packets = 0
    override suspend fun ctrl(op: String, json: String): OtaReply {
        drainReplies()
        return dev.ctrl(json).also { assertEquals(op, it.op) }
    }
    override suspend fun data(packet: ByteArray) {
        if (++packets > cutAfterPackets) throw java.io.IOException("disconnected")
        dev.data(packet)
    }
    override suspend fun nextReply(timeoutMs: Long) = dev.queue.removeFirstOrNull()
    override fun drainReplies() = dev.queue.toList().also { dev.queue.clear() }
}

class BleOtaTest {
    private val image = Random(42).nextBytes(150_000)  // not a multiple of 8 KB: final partial window

    @Test fun cleanTransferInstallsTheImage() = runTest {
        val dev = FakeFeeder()
        var last = 0
        BleOta(FakeLink(dev), image).run { c, _ -> assertTrue(c >= last); last = c }
        assertArrayEquals(image, dev.installed)
        assertEquals(image.size, last)
    }

    @Test fun survivesLostPacketsAndLostAcks() = runTest {
        for (seed in 1..5) {
            val dev = FakeFeeder(dropRate = 0.03, ackDropRate = 0.2, seed = seed)
            BleOta(FakeLink(dev, mtu = 185), image).run()
            assertArrayEquals("seed $seed", image, dev.installed)
        }
    }

    @Test fun exactWindowMultipleDoesNotConfuseEndWithAck() = runTest {
        val img = Random(7).nextBytes(8192 * 10)
        val dev = FakeFeeder()
        BleOta(FakeLink(dev), img).run()
        assertArrayEquals(img, dev.installed)
    }

    @Test fun resumesAfterADroppedConnection() = runTest {
        val dev = FakeFeeder()
        val first = runCatching { BleOta(FakeLink(dev, cutAfterPackets = 200), image).run() }
        assertTrue(first.isFailure)
        val doneBefore = dev.flash.size()
        assertTrue("partial progress kept", doneBefore > 0)
        val link = FakeLink(dev)
        BleOta(link, image).run()
        assertArrayEquals(image, dev.installed)
        assertTrue("resumed, not restarted", link.packets < 200 + (image.size - doneBefore) / 510 + 5)
    }

    @Test fun beginNamesTheTarget() = runTest {
        val seen = mutableListOf<String>()
        val dev = FakeFeeder()
        val inner = FakeLink(dev)
        val spy = object : OtaLink by inner {
            override suspend fun ctrl(op: String, json: String) = inner.ctrl(op, json).also { seen += json }
        }
        BleOta(spy, ByteArray(20_000) { 1 }, "www", "1.2.0").run()
        assertTrue(seen.first(), seen.first().contains(""""target":"www"""") && seen.first().contains(""""version":"1.2.0""""))
    }

    @Test fun reportsVerifyFailure() = runTest {
        val feeder = FakeFeeder()
        val inner = FakeLink(feeder)
        // Corrupt one byte in flight: the feeder's SHA-256 check at "end" must reject the image.
        val corrupting = object : OtaLink by inner {
            override suspend fun data(packet: ByteArray) =
                inner.data(packet.copyOf().also { if (it.size > 10) it[10] = (it[10] + 1).toByte() })
        }
        val e = runCatching { BleOta(corrupting, image).run() }.exceptionOrNull()
        assertTrue("$e", e is OtaException && e.message == "verify failed")
        assertEquals(null, feeder.installed)
    }

    @Test fun endCarriesTheReleaseSignature() = runTest {
        val dev = FakeFeeder()
        val image = Random(7).nextBytes(20_000)
        BleOta(FakeLink(dev), image, sig = "MEUCIQ+sig/==").run()
        assertEquals("""{"op":"end","sig":"MEUCIQ+sig/=="}""", dev.endJson)
        assertArrayEquals(image, dev.installed)
    }
}
