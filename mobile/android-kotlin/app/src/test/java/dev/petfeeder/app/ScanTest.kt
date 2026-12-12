package dev.petfeeder.app

import dev.petfeeder.app.ble.FeederUuids
import dev.petfeeder.app.discovery.isFeeder
import dev.petfeeder.app.discovery.scanFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ScanTest {
    @Test fun recognisedByServiceOrByName() {
        assertTrue(isFeeder(listOf(FeederUuids.SERVICE), null))
        assertTrue(isFeeder(null, "SmartFeed-1A2B"))     // UUID missing from this packet, name in the scan response
        assertTrue(isFeeder(emptyList(), "smartfeed-1a2b"))
    }

    @Test fun otherDevicesAreIgnored() {
        assertFalse(isFeeder(null, null))
        assertFalse(isFeeder(listOf(UUID.randomUUID()), "JBL Flip 6"))
    }

    @Test fun scanFailuresAreExplained() {
        assertTrue(scanFailure(6).contains("wait"))
        assertEquals("Bluetooth scan failed (code 99)", scanFailure(99))
    }
}
