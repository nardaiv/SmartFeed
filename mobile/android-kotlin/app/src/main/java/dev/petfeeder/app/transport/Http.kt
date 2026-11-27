package dev.petfeeder.app.transport

import dev.petfeeder.app.model.ProtocolJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** JSON-over-HTTP helper shared by the LAN (feeder) and cloud (Go server) transports. */
class Http(private val client: OkHttpClient, base: String, private val token: () -> String?) {
    val base = base.trimEnd('/')
    private val jsonType = "application/json".toMediaType()

    fun request(path: String): Request.Builder = Request.Builder().url(base + path).apply {
        token()?.let { header("Authorization", "Bearer $it") }
    }

    suspend fun call(req: Request): Response = suspendCancellableCoroutine { cont ->
        val call = client.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) = cont.resume(response)
        })
    }

    suspend fun text(req: Request): String = withContext(Dispatchers.IO) {
        call(req).use { res ->
            val body = res.body.string()
            if (res.code == 401) throw AuthRequiredException()
            if (!res.isSuccessful) {
                val msg = runCatching { ProtocolJson.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.content }.getOrNull()
                throw IOException(msg ?: "HTTP ${res.code}")
            }
            body
        }
    }

    suspend fun bytes(path: String): ByteArray = withContext(Dispatchers.IO) {
        call(request(path).get().build()).use { res ->
            if (res.code == 401) throw AuthRequiredException()
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            res.body.bytes()
        }
    }

    suspend fun get(path: String) = text(request(path).get().build())
    suspend fun post(path: String, body: String) = text(request(path).post(body.toRequestBody(jsonType)).build())
    suspend fun put(path: String, body: String) = text(request(path).put(body.toRequestBody(jsonType)).build())
    suspend fun delete(path: String) = text(request(path).delete().build())
}
