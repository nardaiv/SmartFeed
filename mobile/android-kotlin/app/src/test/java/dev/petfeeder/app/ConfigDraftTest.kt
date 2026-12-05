package dev.petfeeder.app

import dev.petfeeder.app.model.Config
import dev.petfeeder.app.model.ProtocolJson
import dev.petfeeder.app.ui.ConfigDraft
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The feeder settings page: what it validates and what it sends as the partial set_config. */
class ConfigDraftTest {
    private val config = ProtocolJson.decodeFromString<Config>(
        """{"name":"Kitchen","tz":"WIB-7","feed":{"default_g":25,"chime":false,"grace_min":20},
           "hopper":{"empty_mm":240,"full_mm":45,"low_pct":20},"power":{"oled_timeout_s":30,"eco_sample_min":10,"ble_in_normal":true},
           "ota":{"repo":"me/smartfeed","auto_check":true},"scale":{"factor":411.2},"schedule":[]}""",
    )

    @Test fun unchangedDraftIsValidAndRoundTrips() {
        val a = ConfigDraft(config)
        assertTrue(a.errors().toString(), a.errors().isEmpty())
        assertEquals(ConfigDraft(config).toJson(), a.toJson())
        val feed = a.toJson()["feed"]!!.jsonObject
        assertEquals(25, feed["default_g"]!!.jsonPrimitive.content.toDouble().toInt())
        assertEquals(20, feed["grace_min"]!!.jsonPrimitive.int)
        // Calibration and schedule are not part of this page's save, so it can't overwrite them.
        assertTrue("scale" !in a.toJson() && "schedule" !in a.toJson())
    }

    @Test fun catchesValuesTheFirmwareWouldMisuse() {
        val d = ConfigDraft(config)
        d.fullMm = "300"                       // full must be closer to the sensor than empty
        d.lowPct = "0"
        d.repo = "not a repo"
        d.name = ""
        val e = d.errors().joinToString()
        assertTrue(e, "Full" in e && "Low-food" in e && "repository" in e && "Name" in e)
    }

    @Test fun editedValuesAreSent() {
        val d = ConfigDraft(config)
        d.tz = "WITA-8"; d.portion = 40; d.emptyMm = "260"; d.bleInNormal = false
        val j = d.toJson()
        assertEquals("WITA-8", j["tz"]!!.jsonPrimitive.content)
        assertEquals(260, j["hopper"]!!.jsonObject["empty_mm"]!!.jsonPrimitive.int)
        assertEquals("false", j["power"]!!.jsonObject["ble_in_normal"]!!.jsonPrimitive.content)
    }
}
