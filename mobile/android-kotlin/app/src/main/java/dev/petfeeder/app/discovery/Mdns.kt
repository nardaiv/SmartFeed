// A one-shot mDNS lookup of an IPv4 address (RFC 6762 §5.1), for Android versions whose resolver can't
// look up `.local` names (8–11). Only what that needs: one question out, A records back. Pure JVM.
package dev.petfeeder.app.discovery

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

object Mdns {
    private const val TYPE_A = 1
    private const val CLASS_IN = 1
    private const val UNICAST_REPLY = 0x8000   // "QU" bit: please answer us directly

    val group = InetSocketAddress("224.0.0.251", 5353)

    /** A query packet asking for the A record of [name] (e.g. "smartfeed.local"). */
    fun query(name: String, id: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v ushr 8 and 0xff); out.write(v and 0xff) }
        u16(id); u16(0); u16(1); u16(0); u16(0); u16(0)   // id, flags, 1 question, no records
        for (label in name.trimEnd('.').split('.')) {
            val b = label.toByteArray(Charsets.UTF_8)
            require(b.size in 1..63) { "bad host name: $name" }
            out.write(b.size)
            out.write(b)
        }
        out.write(0)
        u16(TYPE_A); u16(CLASS_IN or UNICAST_REPLY)
        return out.toByteArray()
    }

    /** The IPv4 addresses a response gives for [name]. Anything malformed or unrelated yields an empty list. */
    fun parse(packet: ByteArray, name: String, length: Int = packet.size): List<InetAddress> = try {
        val r = Reader(packet, length)
        r.skip(2)
        val isResponse = r.u16() and 0x8000 != 0
        val questions = r.u16()
        val records = r.u16() + r.u16() + r.u16()   // answers, authorities, additionals
        val found = mutableListOf<InetAddress>()
        if (isResponse) {
            repeat(questions) { r.name(); r.skip(4) }   // the feeder repeats our question
            repeat(records) {
                val owner = r.name()
                val type = r.u16()
                val cls = r.u16() and 0x7fff              // top bit is "cache flush"
                r.skip(4)                                  // TTL
                val len = r.u16()
                if (type == TYPE_A && cls == CLASS_IN && len == 4 && owner.equals(name.trimEnd('.'), ignoreCase = true)) {
                    found += InetAddress.getByAddress(r.bytes(4))
                } else {
                    r.skip(len)
                }
            }
        }
        found
    } catch (_: IndexOutOfBoundsException) {
        emptyList()
    }

    private class Reader(val data: ByteArray, val end: Int) {
        var pos = 0
        fun byte(at: Int): Int {
            if (at >= end) throw IndexOutOfBoundsException()
            return data[at].toInt() and 0xff
        }
        fun u8() = byte(pos).also { pos++ }
        fun u16() = u8() shl 8 or u8()
        fun skip(n: Int) {
            if (pos + n > end) throw IndexOutOfBoundsException()
            pos += n
        }
        fun bytes(n: Int): ByteArray {
            if (pos + n > end) throw IndexOutOfBoundsException()
            return data.copyOfRange(pos, pos + n).also { pos += n }
        }

        /** A domain name, following compression pointers (bounded, so a looping packet can't hang us). */
        fun name(): String {
            val labels = mutableListOf<String>()
            var at = pos
            var jumped = false
            var jumps = 0
            while (true) {
                val len = byte(at)
                if (len and 0xc0 == 0xc0) {
                    if (++jumps > 16) throw IndexOutOfBoundsException()
                    val target = (len and 0x3f) shl 8 or byte(at + 1)
                    if (!jumped) { pos = at + 2; jumped = true }
                    at = target
                } else if (len == 0) {
                    if (!jumped) pos = at + 1
                    return labels.joinToString(".")
                } else {
                    if (len > 63 || at + 1 + len > end) throw IndexOutOfBoundsException()
                    labels += String(data, at + 1, len, Charsets.UTF_8)
                    at += 1 + len
                }
            }
        }
    }

    /**
     * Asks the local network for [name]. Sent from an ordinary port, so the feeder replies straight to us.
     * Returns null if nobody answers after [attempts] tries of [timeoutMs] each. Blocking.
     */
    fun resolve(name: String, target: InetSocketAddress = group, timeoutMs: Int = 1000, attempts: Int = 3): InetAddress? = try {
        DatagramSocket().use { socket ->
            val q = query(name)
            val buf = ByteArray(1500)
            repeat(attempts) {
                socket.send(DatagramPacket(q, q.size, target))
                val deadline = System.nanoTime() + timeoutMs * 1_000_000L
                while (true) {
                    val left = ((deadline - System.nanoTime()) / 1_000_000L).toInt()
                    if (left <= 0) break
                    socket.soTimeout = left
                    val reply = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(reply)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    parse(reply.data, name, reply.length).firstOrNull()?.let { return it }
                }
            }
            null
        }
    } catch (_: IOException) {   // no network, or multicast not permitted
        null
    }
}
