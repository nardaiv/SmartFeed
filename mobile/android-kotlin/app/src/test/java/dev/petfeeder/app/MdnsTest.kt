package dev.petfeeder.app

import dev.petfeeder.app.discovery.Mdns
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.concurrent.thread
import kotlin.random.Random

class MdnsTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun label(s: String) = bytes(s.length) + s.toByteArray()
    private val smartfeed = label("smartfeed") + label("local") + bytes(0)

    /** What the feeder sends to a one-shot query: the question repeated, then an A record pointing back at it. */
    private fun reply(ip: IntArray = intArrayOf(192, 168, 1, 50), owner: ByteArray = bytes(0xc0, 12), type: Int = 1, flags: Int = 0x84) =
        bytes(0, 0, flags, 0, 0, 1, 0, 1, 0, 0, 0, 0) + smartfeed + bytes(0, 1, 0, 1) +
            owner + bytes(0, type, 0x80, 1, 0, 0, 0, 120, 0, 4, *ip)

    @Test fun queryAsksForTheARecordWithAUnicastReply() {
        val expected = bytes(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0) + smartfeed + bytes(0, 1, 0x80, 1)
        assertArrayEquals(expected, Mdns.query("smartfeed.local"))
        assertArrayEquals(expected, Mdns.query("smartfeed.local."))
    }

    @Test fun readsTheAddressThroughACompressedName() {
        assertEquals(listOf("192.168.1.50"), Mdns.parse(reply(), "smartfeed.local").map { it.hostAddress })
        assertEquals(1, Mdns.parse(reply(), "SmartFeed.LOCAL").size)
    }

    @Test fun ignoresOtherNamesTypesAndQueries() {
        assertEquals(emptyList<InetAddress>(), Mdns.parse(reply(), "printer.local"))
        assertEquals(emptyList<InetAddress>(), Mdns.parse(reply(type = 16), "smartfeed.local"))
        assertEquals(emptyList<InetAddress>(), Mdns.parse(reply(flags = 0), "smartfeed.local"))   // someone else's query
    }

    @Test fun survivesTruncatedLoopingAndRandomPackets() {
        val full = reply()
        for (n in 0 until full.size) assertEquals("cut at $n", emptyList<InetAddress>(), Mdns.parse(full.copyOf(n), "smartfeed.local"))
        // A name that points at itself must not hang.
        val loop = bytes(0, 0, 0x84, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0xc0, 12, 0, 1, 0, 1, 0, 0, 0, 1, 0, 4, 1, 2, 3, 4)
        assertEquals(emptyList<InetAddress>(), Mdns.parse(loop, "smartfeed.local"))
        val random = Random(1)
        repeat(2000) { Mdns.parse(random.nextBytes(random.nextInt(0, 120)).also { if (it.size > 3) it[2] = 0x84.toByte() }, "smartfeed.local") }
    }

    @Test fun resolvesAgainstAFeederThatRepliesToOurPort() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { feeder ->
            val answering = thread {
                val q = DatagramPacket(ByteArray(512), 512)
                feeder.receive(q)                       // the first query is ignored: the retry must cover it
                feeder.receive(q)
                val r = reply()
                feeder.send(DatagramPacket(r, r.size, q.socketAddress))
            }
            val got = Mdns.resolve("smartfeed.local", InetSocketAddress(InetAddress.getLoopbackAddress(), feeder.localPort), timeoutMs = 300)
            answering.join(2000)
            assertEquals("192.168.1.50", got?.hostAddress)
        }
    }

    @Test fun givesUpWhenNobodyAnswers() {
        DatagramSocket(0, InetAddress.getLoopbackAddress()).use { silent ->
            assertNull(Mdns.resolve("smartfeed.local", InetSocketAddress(InetAddress.getLoopbackAddress(), silent.localPort), timeoutMs = 50, attempts = 2))
        }
    }
}
