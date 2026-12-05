// Client for the Go server's user API (docs/protocol.md §5). Opt-in: nothing local needs an account.
package dev.petfeeder.app.cloud

import dev.petfeeder.app.model.ProtocolJson
import dev.petfeeder.app.transport.Http
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

@Serializable
data class CloudDevice(val id: String, val name: String = "", val fw: String = "", @SerialName("last_seen") val lastSeen: Long = 0, val online: Boolean = false)

@Serializable
data class Claim(val code: String, @SerialName("expires_at") val expiresAt: Long = 0)

/** What the server offers (`GET /api/v1/config`); `googleClientId` is empty when Google sign-in is off. */
@Serializable
data class PublicConfig(val googleClientId: String = "", val signupEnabled: Boolean = true)

/** [serverUrl] is any instance (default hosted or self-hosted): the domain is just this setting. */
class CloudClient(val client: OkHttpClient, serverUrl: String, var token: String? = null) {
    val http = Http(client, serverUrl) { token }
    val serverUrl get() = http.base

    /** Logs in (or signs up) and keeps the session token for `Authorization: Bearer`. */
    suspend fun login(email: String, password: String, signup: Boolean = false): String {
        val body = buildJsonObject { put("email", email); put("password", password) }.toString()
        if (signup) http.post("/api/v1/auth/signup", body)
        val res = ProtocolJson.parseToJsonElement(http.post("/api/v1/auth/login", body)).jsonObject
        return res["token"]!!.jsonPrimitive.content.also { token = it }
    }

    suspend fun publicConfig(): PublicConfig = ProtocolJson.decodeFromString(http.get("/api/v1/config"))

    /** Signs in with a Google ID token (the server verifies it); keeps the same session token as [login]. */
    suspend fun googleLogin(idToken: String): String {
        val body = buildJsonObject { put("id_token", idToken) }.toString()
        val res = ProtocolJson.parseToJsonElement(http.post("/api/v1/auth/google", body)).jsonObject
        return res["token"]!!.jsonPrimitive.content.also { token = it }
    }

    suspend fun logout() {
        runCatching { http.post("/api/v1/auth/logout", "{}") }
        token = null
    }

    suspend fun devices(): List<CloudDevice> = ProtocolJson.decodeFromString(http.get("/api/v1/devices"))

    /** 6-digit code, valid 10 min; the feeder redeems it with `cloud_claim{url, code}`. */
    suspend fun createClaim(): Claim = ProtocolJson.decodeFromString(http.post("/api/v1/claims", "{}"))

    suspend fun unpair(deviceId: String) { http.delete("/api/v1/devices/$deviceId") }

    /** kind: fcm | ntfy | webpush | webhook. */
    suspend fun addPushTarget(kind: String, value: String) {
        http.post("/api/v1/push/targets", buildJsonObject { put("kind", kind); put("value", value) }.toString())
    }
}
