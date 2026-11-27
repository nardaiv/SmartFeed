package dev.petfeeder.app.update

import dev.petfeeder.app.core.compareSemver
import dev.petfeeder.app.ota.BleOta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * The phone does the internet part of BLE OTA (plan.md Phase 12): download firmware.bin from the
 * GitHub release and check its size and SHA-256 against manifest.json before anything reaches the feeder.
 */
class FirmwareDownloader(private val client: OkHttpClient) {
    fun checkCompatible(m: Manifest, currentFw: String, board: String) {
        if (m.board.isNotEmpty() && board.isNotEmpty() && m.board != board) throw IOException("release is for ${m.board}, feeder is $board")
        if (compareSemver(currentFw, m.minFrom) < 0) throw IOException("update to ${m.minFrom} first (feeder has $currentFw)")
    }

    suspend fun download(part: ManifestPart): ByteArray = withContext(Dispatchers.IO) {
        if (part.size > 4L * 1024 * 1024) throw IOException("image larger than the 4 MB OTA slot")
        val bytes = client.newCall(Request.Builder().url(part.url).build()).execute().use { res ->
            if (!res.isSuccessful) throw IOException("download ${res.code}")
            res.body.bytes()
        }
        if (bytes.size.toLong() != part.size) throw IOException("size mismatch: ${bytes.size} != ${part.size}")
        val sha = BleOta.sha256Hex(bytes)
        if (!sha.equals(part.sha256, ignoreCase = true)) throw IOException("SHA-256 mismatch, download corrupted")
        bytes
    }
}
