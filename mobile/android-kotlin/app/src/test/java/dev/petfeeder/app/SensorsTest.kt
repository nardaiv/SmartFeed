package dev.petfeeder.app

import dev.petfeeder.app.core.Freshness
import dev.petfeeder.app.core.batteryText
import dev.petfeeder.app.core.feedProgress
import dev.petfeeder.app.core.freshness
import dev.petfeeder.app.model.ProtocolJson
import dev.petfeeder.app.model.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorsTest {
    @Test fun noBatteryIsSaidPlainly() {
        val t = batteryText(Status(battery = false, vbatMv = 4100))
        assertEquals("No battery (powered by USB)", t.text)
        assertFalse(t.warn)
    }

    @Test fun batteryShowsVoltsAndWarnsWhenLow() {
        assertEquals("3.98 V", batteryText(Status(battery = true, vbatMv = 3980)).text)
        assertTrue(batteryText(Status(battery = true, vbatMv = 3300)).warn)
    }

    @Test fun enabledButUnreadIsNotInvented() {
        assertEquals("Waiting for a reading", batteryText(Status(battery = true)).text)
    }

    @Test fun oldFirmwareWithoutTheFlag() {
        assertEquals("3.90 V", batteryText(Status(vbatMv = 3900)).text)
        assertEquals("Not reported by this firmware", batteryText(Status()).text)
    }

    @Test fun freshnessLabels() {
        assertEquals("Live" to Freshness.Live, freshness(2))
        assertEquals("Updated 12 s ago" to Freshness.Slow, freshness(12))
        assertEquals(Freshness.Stale, freshness(45).second)
        assertEquals("Updated 5 min ago", freshness(300).first)
    }

    @Test fun progressOnlyWhileFeeding() {
        assertNull(feedProgress(Status(feeder = "idle", feedTargetG = 30.0)))
        assertEquals(12.0 to 30.0, feedProgress(Status(feeder = "dispensing", feedTargetG = 30.0, feedDispensedG = 12.0)))
        assertEquals(30.0 to 30.0, feedProgress(Status(feeder = "settle", feedTargetG = 30.0, feedDispensedG = 31.2)))
    }

    @Test fun statusParsesNewAndOldShapes() {
        val s = ProtocolJson.decodeFromString<Status>("""{"vbat_mv":0,"battery":false,"feed_target_g":30.0,"feed_dispensed_g":4.5,"future":1}""")
        assertEquals(false, s.battery)
        assertEquals(4.5, s.feedDispensedG, 0.0)
        assertNull(ProtocolJson.decodeFromString<Status>("""{"vbat_mv":3900}""").battery)
    }
}
