package dev.petfeeder.app

import dev.petfeeder.app.ble.PairingPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingPromptTest {
    @Test fun onlySixDigitsAreAccepted() {
        assertTrue(PairingPrompt.valid("012345"))
        assertFalse(PairingPrompt.valid("12345"))
        assertFalse(PairingPrompt.valid("1234567"))
        assertFalse(PairingPrompt.valid("12a456"))
    }

    @Test fun invalidCodesAreNotSent() {
        PairingPrompt.submit("12")
        assertNull(PairingPrompt.codes.tryReceive().getOrNull())
        PairingPrompt.submit("654321")
        assertEquals("654321", PairingPrompt.codes.tryReceive().getOrNull())
    }
}
