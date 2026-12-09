// How the app turns "smartfeed.local" into an IP (plan.md §17 L1): Android's own resolver first (it can do
// it on new versions), then our mDNS query, then the last address that worked, after checking that the
// same feeder still answers there. Every other host name goes straight to the system resolver.
package dev.petfeeder.app.discovery

import android.content.Context
import android.net.wifi.WifiManager
import androidx.core.content.edit
import dev.petfeeder.app.model.Info
import dev.petfeeder.app.model.ProtocolJson
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** The last address of a feeder that worked, and which feeder it was. */
data class KnownAddress(val ip: String, val port: Int, val deviceId: String)

interface NameCache {
    fun get(host: String): KnownAddress?
    fun put(host: String, address: KnownAddress)
    fun remove(host: String)
}

class MemoryNameCache : NameCache {
    private val map = java.util.concurrent.ConcurrentHashMap<String, KnownAddress>()
    override fun get(host: String) = map[host.lowercase()]
    override fun put(host: String, address: KnownAddress) { map[host.lowercase()] = address }
    override fun remove(host: String) { map.remove(host.lowercase()) }
}

class PrefsNameCache(context: Context) : NameCache {
    private val prefs = context.getSharedPreferences("known_addresses", Context.MODE_PRIVATE)
    override fun get(host: String): KnownAddress? {
        val p = prefs.getString(host.lowercase(), null)?.split('|') ?: return null
        return if (p.size == 3) KnownAddress(p[0], p[1].toIntOrNull() ?: 80, p[2]) else null
    }
    override fun put(host: String, address: KnownAddress) =
        prefs.edit { putString(host.lowercase(), "${address.ip}|${address.port}|${address.deviceId}") }
    override fun remove(host: String) = prefs.edit { remove(host.lowercase()) }
}

class LocalNameDns(
    var cache: NameCache = MemoryNameCache(),
    private val system: Dns = Dns.SYSTEM,
    var mdns: (String) -> InetAddress? = { Mdns.resolve(it) },
    /** The device ID answering at ip:port, or null if nothing does. No PIN token is sent. */
    private val identify: (ip: String, port: Int) -> String? = ::askDeviceId,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        if (!isLocalName(hostname)) return system.lookup(hostname)
        try {
            return system.lookup(hostname)
        } catch (_: UnknownHostException) {
            // Android 11 and older: carry on below.
        }
        mdns(hostname)?.let { return listOf(it) }
        val known = cache.get(hostname) ?: throw UnknownHostException("No feeder answered to $hostname")
        when (identify(known.ip, known.port)) {
            known.deviceId -> return listOf(InetAddress.getByName(known.ip))
            null -> {}                        // asleep or away from home: keep it for later
            else -> cache.remove(hostname)    // something else has that address now
        }
        throw UnknownHostException("No feeder answered to $hostname")
    }

    /** Remembers where [baseUrl]'s feeder is, if the URL uses a `.local` name. */
    fun remember(baseUrl: HttpUrl, ip: String, deviceId: String) {
        if (isLocalName(baseUrl.host) && ip.isNotBlank() && deviceId.isNotBlank()) {
            cache.put(baseUrl.host, KnownAddress(ip, baseUrl.port, deviceId))
        }
    }

    /**
     * For a feeder picked from the search list (an IP URL): the `.local` URL instead, when that name points
     * to the same address, so the saved feeder survives the router giving it a new IP.
     */
    fun preferName(baseUrl: HttpUrl, name: String = FEEDER_NAME): HttpUrl {
        if (isLocalName(baseUrl.host)) return baseUrl
        val addresses = runCatching { lookup(name) }.getOrDefault(emptyList())
        return if (addresses.any { it.hostAddress == baseUrl.host }) baseUrl.newBuilder().host(name).build() else baseUrl
    }

    companion object {
        const val FEEDER_NAME = "smartfeed.local"   // the firmware's MDNS_NAME

        /** The instance the app's HTTP client uses; [install] gives it a persistent cache. */
        val shared = LocalNameDns()

        fun isLocalName(host: String) = host.trimEnd('.').endsWith(".local", ignoreCase = true)

        fun install(context: Context) {
            val app = context.applicationContext
            shared.cache = PrefsNameCache(app)
            val wifi = app.getSystemService(WifiManager::class.java)
            shared.mdns = { name ->
                val lock = wifi?.createMulticastLock("smartfeed-mdns")
                runCatching { lock?.acquire() }
                try {
                    Mdns.resolve(name)
                } finally {
                    runCatching { if (lock?.isHeld == true) lock.release() }
                }
            }
        }

        private val probe by lazy {
            OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).callTimeout(4, TimeUnit.SECONDS)
                .followRedirects(false).build()
        }

        private fun askDeviceId(ip: String, port: Int): String? = runCatching {
            val url = HttpUrl.Builder().scheme("http").host(ip).port(port).addPathSegments("api/info").build()
            probe.newCall(Request.Builder().url(url).build()).execute().use { res ->
                // Something answered: an unreadable reply means it is not our feeder ("").
                runCatching { ProtocolJson.decodeFromString<Info>(res.body.string()).deviceId }.getOrDefault("")
            }
        }.getOrNull()
    }
}
