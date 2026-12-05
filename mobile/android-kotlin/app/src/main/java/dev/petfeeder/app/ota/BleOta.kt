// BLE OTA (plan.md Phase 12, docs/protocol.md §4). The phone has already downloaded and checked firmware.bin;
// this streams it to the feeder. Pure Kotlin over [OtaLink], so it is tested against a simulated feeder.
//
//   ctrl {"op":"begin",size,sha256} → {ok,next_offset}   (same size+sha again = resume / "where are you?")
//   data [u32 offset LE][bytes]  (write without response)
//   ctrl notify {ok:true,next_offset} after each 8 KB window; {ok:false,next_offset,error:"gap"} on a gap
//   ctrl {"op":"end","sig":"<base64>"} → SHA-256 + signature checked on the feeder → {ok:true} → it reboots (rollback if unhealthy)
package dev.petfeeder.app.ota

import dev.petfeeder.app.ble.BleFraming
import java.io.IOException
import java.security.MessageDigest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** `op` = what the reply answers: begin/end/abort, or window/gap/data for data writes. */
data class OtaReply(val op: String, val ok: Boolean, val nextOffset: Int, val error: String? = null)

interface OtaLink {
    val mtu: Int
    /** Writes a ctrl JSON and returns the reply whose `op` is [op] (throws on timeout). */
    suspend fun ctrl(op: String, json: String): OtaReply
    /** Writes one ota_data packet (without response). */
    suspend fun data(packet: ByteArray)
    /** The next reply to a data write (window/gap/data), or null after [timeoutMs]. */
    suspend fun nextReply(timeoutMs: Long): OtaReply?
    /** Drops replies that are already queued. */
    fun drainReplies(): List<OtaReply>
}

class OtaException(msg: String) : IOException(msg)

/** [target] "firmware" (reboots after "end") or "www" (the web UI file on LittleFS, no reboot). */
class BleOta(
    private val link: OtaLink,
    private val image: ByteArray,
    target: String = "firmware",
    version: String? = null,
    /** Release signature from manifest.json; the feeder refuses the image without a valid one (R5). */
    private val sig: String = "",
) {
    val sha256: String = sha256Hex(image)
    private val size = image.size
    private val begin = buildString {
        append("""{"op":"begin","size":$size,"sha256":"$sha256","target":"$target"""")
        version?.let { append(""","version":"$it"""") }
        append("}")
    }

    /** Streams the image; resumes from wherever the feeder already is. [onProgress] gets bytes confirmed. */
    suspend fun run(onProgress: (confirmed: Int, total: Int) -> Unit = { _, _ -> }) {
        var offset = start(link.ctrl("begin", begin))
        var stalls = 0
        val chunk = BleFraming.otaChunk(link.mtu)
        while (true) {
            while (offset < size) {
                onProgress(offset, size)
                val windowEnd = minOf(size, (offset / WINDOW + 1) * WINDOW)
                var o = offset
                while (o < windowEnd) {
                    val n = minOf(chunk, windowEnd - o)
                    link.data(BleFraming.otaPacket(o, image, o, n))
                    o += n
                }
                if (windowEnd == size) break  // a final partial window gets no ack: ask below
                val reply = link.nextReply(ACK_TIMEOUT_MS)
                val replies = listOfNotNull(reply) + link.drainReplies()
                replies.firstOrNull { !it.ok && it.op != "gap" }?.let { throw OtaException(it.error ?: "flash write failed") }
                offset = if (replies.isEmpty()) {
                    if (++stalls > MAX_STALLS) throw OtaException("the feeder stopped answering")
                    start(link.ctrl("begin", begin))   // lost ack: ask where it is
                } else {
                    stalls = 0
                    // next_offset only grows on the feeder, so the largest one is the truth.
                    replies.maxOf { it.nextOffset }
                }
            }
            link.drainReplies()
            val at = start(link.ctrl("begin", begin))
            if (at >= size) break
            if (++stalls > MAX_STALLS) throw OtaException("could not finish the transfer")
            offset = at
        }
        onProgress(size, size)
        val end = link.ctrl("end", buildJsonObject { put("op", "end"); put("sig", sig) }.toString())
        if (!end.ok) throw OtaException(end.error ?: "the feeder rejected the image")
    }

    suspend fun abort() {
        runCatching { link.ctrl("abort", """{"op":"abort"}""") }
    }

    private fun start(r: OtaReply): Int {
        if (!r.ok) throw OtaException(r.error ?: "begin failed")
        return r.nextOffset.coerceIn(0, size)
    }

    companion object {
        const val WINDOW = 8192           // must match OTA_WINDOW in hardware/src/services/ble_service.cpp
        const val ACK_TIMEOUT_MS = 4_000L
        const val MAX_STALLS = 8

        fun sha256Hex(b: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    }
}
