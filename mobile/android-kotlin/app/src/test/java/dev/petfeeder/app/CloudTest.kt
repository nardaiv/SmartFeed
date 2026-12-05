package dev.petfeeder.app

import dev.petfeeder.app.cloud.CloudClient
import dev.petfeeder.app.transport.AuthRequiredException
import dev.petfeeder.app.transport.CloudTransport
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class CloudTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.close()

    private fun respond(body: String, code: Int = 200) = server.enqueue(MockResponse.Builder().code(code).body(body).build())

    @Test fun loginKeepsBearerTokenForLaterCalls() = runTest {
        val c = CloudClient(http, server.url("/").toString())
        respond("""{"ok":true,"token":"sess-1"}""")
        assertEquals("sess-1", c.login("a@b.co", "password1"))
        assertEquals("/api/v1/auth/login", server.takeRequest().url.encodedPath)

        respond("""[{"id":"pf-1","name":"Mochi","fw":"1.0.0","last_seen":5,"online":true}]""")
        val devs = c.devices()
        assertEquals("Mochi", devs.single().name)
        assertEquals("Bearer sess-1", server.takeRequest().headers["Authorization"])
    }

    @Test fun googleLoginPostsTheIdTokenAndKeepsTheSession() = runTest {
        val c = CloudClient(http, server.url("/").toString())
        respond("""{"googleClientId":"web-id.apps.googleusercontent.com","signupEnabled":false,"somethingNew":1}""")
        val cfg = c.publicConfig()
        assertEquals("web-id.apps.googleusercontent.com", cfg.googleClientId)
        assertEquals(false, cfg.signupEnabled)
        assertEquals("/api/v1/config", server.takeRequest().url.encodedPath)

        respond("""{"ok":true,"token":"sess-g"}""")
        assertEquals("sess-g", c.googleLogin("eyJ.fake.token"))
        val req = server.takeRequest()
        assertEquals("/api/v1/auth/google", req.url.encodedPath)
        assertEquals("""{"id_token":"eyJ.fake.token"}""", req.body!!.utf8())

        respond("[]")
        c.devices()
        assertEquals("Bearer sess-g", server.takeRequest().headers["Authorization"])
    }

    @Test fun publicConfigDefaultsWhenTheServerHasNoGoogle() = runTest {
        respond("""{"googleClientId":""}""")
        val cfg = CloudClient(http, server.url("/").toString()).publicConfig()
        assertEquals("", cfg.googleClientId)
        assertEquals(true, cfg.signupEnabled)
    }

    @Test fun transportUsesDeviceScopedEndpoints() = runTest {
        val t = CloudTransport(CloudClient(http, server.url("/").toString(), "tok"), "pf-1")
        respond("""{"ts":1,"bowl_g":10.5,"hopper_pct":40,"online":false}""")
        assertEquals(10.5, t.status().bowlG, 0.0)
        assertEquals("/api/v1/devices/pf-1/status", server.takeRequest().url.encodedPath)

        respond("""{"id":"x","ok":true}""")
        t.command("feed")
        assertEquals("/api/v1/devices/pf-1/commands", server.takeRequest().url.encodedPath)

        respond("""[{"ts":1795050000,"bowl_g":3.0,"hopper_mm":100,"vbat_mv":4000,"type":"sample","unsynced":false,"eco":true}]""")
        assertTrue(t.logs(0, 2_000_000_000).single().eco)
        server.takeRequest()

        respond("""{"error":"not logged in"}""", 401)
        assertTrue(runCatching { t.info() }.exceptionOrNull() is AuthRequiredException)
    }

    /** Against a real server: CLOUD_E2E_URL=http://127.0.0.1:8080 ./gradlew testDebugUnitTest */
    @Test fun endToEndAgainstGoServer() = runTest {
        val url = System.getenv("CLOUD_E2E_URL")
        assumeTrue("set CLOUD_E2E_URL to run", !url.isNullOrBlank())
        val c = CloudClient(http, url!!)
        val email = "e2e-${System.nanoTime()}@example.com"
        c.login(email, "correct horse battery", signup = true)
        assertTrue(c.devices().isEmpty())
        val claim = c.createClaim()
        assertTrue(claim.code.matches(Regex("\\d{6}")))
        c.addPushTarget("ntfy", "petfeeder-e2e-test")
        c.logout()
        assertTrue(runCatching { c.devices() }.exceptionOrNull() is AuthRequiredException)
    }
}
