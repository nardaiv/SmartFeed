package dev.petfeeder.app

import dev.petfeeder.app.core.LogCodec
import dev.petfeeder.app.model.LogRecord
import dev.petfeeder.app.transport.AuthRequiredException
import dev.petfeeder.app.transport.CommandFailedException
import dev.petfeeder.app.transport.LanTransport
import dev.petfeeder.app.transport.Live
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LanTransportTest {
    private val server = MockWebServer()
    private lateinit var lan: LanTransport

    @Before fun setUp() {
        server.start()
        lan = LanTransport(server.url("/").toString().trimEnd('/'))
    }

    @After fun tearDown() = server.close()

    private fun respond(code: Int = 200, body: String) = server.enqueue(MockResponse.Builder().code(code).body(body).build())

    @Test fun parsesInfoAndIgnoresUnknownFields() = runTest {
        respond(body = """{"proto":1,"device_id":"pf-1a2b","fw":"1.0.0","mode":"normal","time_synced":false,"future_field":42}""")
        val info = lan.info()
        assertEquals("pf-1a2b", info.deviceId)
        assertEquals(false, info.timeSynced)
    }

    @Test fun commandSendsJsonAndChecksAck() = runTest {
        respond(body = """{"id":"","ok":true}""")
        lan.command("feed", buildJsonObject { put("grams", 20) })
        val req = server.takeRequest()
        assertEquals("/api/command", req.url.encodedPath)
        assertEquals("""{"cmd":"feed","args":{"grams":20}}""", req.body?.utf8())

        respond(body = """{"ok":false,"error":"busy"}""")
        val e = runCatching { lan.command("feed") }.exceptionOrNull()
        assertTrue(e is CommandFailedException && e.message == "busy")
    }

    @Test fun pinFlowAttachesBearerToken() = runTest {
        respond(code = 401, body = """{"error":"PIN required"}""")
        assertTrue(runCatching { lan.command("tare") }.exceptionOrNull() is AuthRequiredException)
        server.takeRequest()

        respond(body = """{"token":"tok-1"}""")
        assertEquals("tok-1", lan.auth("1234"))
        server.takeRequest()
        respond(body = """{"ok":true}""")
        lan.command("tare")
        assertEquals("Bearer tok-1", server.takeRequest().headers["Authorization"])
    }

    @Test fun decodesBinaryLogs() = runTest {
        val recs = listOf(LogRecord(1795050000, 0.0, 100, 4100, "sample"), LogRecord(1795050060, 30.0, 102, 4100, "feed"))
        server.enqueue(MockResponse.Builder().body(Buffer().write(recs.map(LogCodec::encode).reduce(ByteArray::plus))).build())
        assertEquals(recs, lan.logs(1795050000, 1795050100))
        assertEquals("from=1795050000&to=1795050100", server.takeRequest().url.encodedQuery)
    }

    @Test fun parsesWebSocketFrames() {
        val s = LanTransport.parseFrame("""{"t":"status","d":{"ts":5,"bowl_g":42.5,"hopper_pct":63,"feeder":"idle"}}""")
        assertEquals(42.5, (s as Live.StatusUpdate).status.bowlG, 0.0)
        val e = LanTransport.parseFrame("""{"t":"event","d":{"ts":6,"type":"feed_fault","source":"schedule","data":{"reason":"jam"}}}""")
        assertEquals("feed_fault", (e as Live.Event).event.type)
        assertEquals(null, LanTransport.parseFrame("""{"t":"hb","d":{"ts":7}}"""))
    }

    @Test fun wifiScanPollsWhileScanningThenSortsAndDedupes() = runTest {
        respond(code = 202, body = """{"scanning":true}""")
        respond(body = """[{"ssid":"Far","rssi":-80,"secure":true},{"ssid":"","rssi":-40,"secure":false},
            {"ssid":"Home","rssi":-50,"secure":true},{"ssid":"Far","rssi":-85,"secure":true}]""")
        val nets = lan.scanWifi()
        assertEquals(listOf("Home", "Far"), nets.map { it.ssid })   // hidden dropped, strongest first, one "Far"
        assertEquals(-80, nets[1].rssi)
        assertEquals("/api/wifi/scan", server.takeRequest().url.encodedPath)
    }

    @Test fun setPinLogsInAgainWithTheNewPin() = runTest {
        respond(body = """{"ok":true,"pin_set":true}""")
        respond(body = """{"ok":true,"token":"t-new"}""")
        lan.setPin("2468")
        assertEquals("/api/auth/pin", server.takeRequest().url.encodedPath)
        assertEquals("/api/auth", server.takeRequest().url.encodedPath)
        assertEquals("t-new", lan.token)
    }
}
