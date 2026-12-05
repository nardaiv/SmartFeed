// Update check through the GitHub API (plan.md §6.7), same rules as frontend/src/lib/github.ts:
// only offer "Update" when the latest release is newer than the firmware the feeder reports.
package dev.petfeeder.app.update

import dev.petfeeder.app.core.compareSemver
import dev.petfeeder.app.model.ProtocolJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

@Serializable
data class GhAsset(val name: String, @SerialName("browser_download_url") val url: String, val size: Long = 0)

@Serializable
data class GhRelease(
    @SerialName("tag_name") val tag: String,
    val body: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    val assets: List<GhAsset> = emptyList(),
) {
    val version get() = tag.removePrefix("v")
    fun asset(name: String) = assets.firstOrNull { it.name == name }
}

/**
 * One file of manifest.json, published with every release (docs/protocol.md §6).
 * [sig]: base64 ECDSA P-256 signature over the file's SHA-256, checked by the feeder (plan.md §15 R5).
 */
@Serializable
data class ManifestPart(val url: String, val size: Long, val sha256: String, val sig: String = "")

@Serializable
data class Manifest(
    val version: String,
    @SerialName("min_from") val minFrom: String = "0.0.0",
    val board: String = "",
    val firmware: ManifestPart,
    val www: ManifestPart? = null,
    val notes: String = "",
)

class GitHubReleases(
    private val client: OkHttpClient,
    private val apiBase: String = "https://api.github.com",
) {
    private var cache: Triple<String, Long, GhRelease>? = null

    /** Latest release, cached for 1 h (unauthenticated limit: 60 requests/h per IP). Null if the repo is unset. */
    suspend fun latest(repo: String, force: Boolean = false): GhRelease? {
        if (repo.isBlank() || "OWNER" in repo) return null
        cache?.let { (r, at, rel) -> if (!force && r == repo && System.currentTimeMillis() - at < 3_600_000) return rel }
        val rel: GhRelease = ProtocolJson.decodeFromString(get("$apiBase/repos/$repo/releases/latest", github = true))
        cache = Triple(repo, System.currentTimeMillis(), rel)
        return rel
    }

    suspend fun manifest(release: GhRelease): Manifest {
        val url = release.asset("manifest.json")?.url ?: throw IOException("release ${release.tag} has no manifest.json")
        return ProtocolJson.decodeFromString(get(url, github = false))
    }

    private suspend fun get(url: String, github: Boolean): String = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).apply {
            if (github) header("Accept", "application/vnd.github+json")
        }.build()
        client.newCall(req).execute().use { res ->
            if (!res.isSuccessful) throw IOException("GET $url → ${res.code}")
            res.body.string()
        }
    }

    companion object {
        fun updateAvailable(current: String, release: GhRelease?) = release != null && compareSemver(release.version, current) > 0
    }
}
