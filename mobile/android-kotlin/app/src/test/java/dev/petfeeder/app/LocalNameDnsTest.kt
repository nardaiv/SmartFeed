package dev.petfeeder.app

import dev.petfeeder.app.discovery.KnownAddress
import dev.petfeeder.app.discovery.LocalNameDns
import dev.petfeeder.app.discovery.MemoryNameCache
import dev.petfeeder.app.transport.LanTransport
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class LocalNameDnsTest {
    private val name = "smartfeed.local"
    private fun ip(s: String) = InetAddress.getByName(s)
    private val oldAndroid = object : Dns {          // can't do `.local`
        override fun lookup(hostname: String): List<InetAddress> =
            if (hostname.endsWith(".local")) throw UnknownHostException(hostname) else listOf(ip("10.0.0.9"))
    }
    private val calls = mutableListOf<String>()

    private fun dns(system: Dns = oldAndroid, mdns: String? = null, answering: String? = null, cache: MemoryNameCache = MemoryNameCache()) =
        LocalNameDns(cache, system, { calls += "mdns"; mdns?.let(::ip) }, { _, _ -> calls += "identify"; answering })

    @Test fun otherHostsGoStraightToTheSystem() {
        assertEquals(listOf(ip("10.0.0.9")), dns().lookup("api.github.com"))
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun newAndroidNeedsNothingElse() {
        val system = object : Dns { override fun lookup(hostname: String) = listOf(ip("192.168.1.7")) }
        assertEquals(listOf(ip("192.168.1.7")), dns(system).lookup(name))
        assertEquals(emptyList<String>(), calls)
    }

    @Test fun oldAndroidUsesMdns() {
        assertEquals(listOf(ip("192.168.1.50")), dns(mdns = "192.168.1.50").lookup(name))
        assertEquals(listOf("mdns"), calls)
    }

    @Test fun fallsBackToTheLastAddressOfTheSameFeeder() {
        val cache = MemoryNameCache().apply { put(name, KnownAddress("192.168.1.50", 80, "pf-1")) }
        assertEquals(listOf(ip("192.168.1.50")), dns(answering = "pf-1", cache = cache).lookup(name))
        assertEquals(listOf("mdns", "identify"), calls)
    }

    @Test fun neverUsesAnAddressThatNowBelongsToSomethingElse() {
        val cache = MemoryNameCache().apply { put(name, KnownAddress("192.168.1.50", 80, "pf-1")) }
        assertThrows(UnknownHostException::class.java) { dns(answering = "pf-2", cache = cache).lookup(name) }
        assertNull(cache.get(name))
    }

    @Test fun keepsTheAddressWhileTheFeederIsAsleep() {
        val cache = MemoryNameCache().apply { put(name, KnownAddress("192.168.1.50", 80, "pf-1")) }
        assertThrows(UnknownHostException::class.java) { dns(answering = null, cache = cache).lookup(name) }
        assertEquals("pf-1", cache.get(name)?.deviceId)
    }

    @Test fun remembersOnlyLocalNames() {
        val cache = MemoryNameCache()
        val d = dns(cache = cache)
        d.remember("http://192.168.1.50".toHttpUrl(), "192.168.1.50", "pf-1")
        d.remember("http://smartfeed.local".toHttpUrl(), "", "pf-1")
        assertNull(cache.get(name))
        d.remember("http://smartfeed.local:8080".toHttpUrl(), "192.168.1.50", "pf-1")
        assertEquals(KnownAddress("192.168.1.50", 8080, "pf-1"), cache.get(name))
    }

    @Test fun swapsAnIpForTheNameOnlyWhenTheyMatch() {
        val d = dns(mdns = "192.168.1.50")
        assertEquals("http://smartfeed.local/", d.preferName("http://192.168.1.50".toHttpUrl()).toString())
        assertEquals("http://192.168.1.99/", d.preferName("http://192.168.1.99".toHttpUrl()).toString())   // a second feeder
    }

    @Test fun lanTransportReachesTheFeederByName() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("""{"device_id":"pf-1"}""").build())
            val client = OkHttpClient.Builder().dns(dns(mdns = "127.0.0.1")).build()
            assertEquals("pf-1", LanTransport("http://$name:${server.port}", client = client).info().deviceId)
        }
    }
}
