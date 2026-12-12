package dev.petfeeder.app.ble

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-app passkey entry. Some phones (Xiaomi/HyperOS in particular) never show Android's pairing dialog or its
 * notification, so the app asks for the 6-digit code shown on the feeder's OLED itself and answers the pairing
 * request with it ([GattClient.awaitBond]). Security is unchanged: it is still passkey (MITM-protected) pairing.
 */
object PairingPrompt {
    private val _waiting = MutableStateFlow<String?>(null)
    /** Name of the feeder waiting for its code, or null when no pairing is in progress. */
    val waiting: StateFlow<String?> = _waiting.asStateFlow()

    internal val codes = Channel<String>(Channel.CONFLATED)

    /** True for exactly 6 digits, the passkey format the feeder shows. */
    fun valid(code: String) = code.length == 6 && code.all(Char::isDigit)

    fun submit(code: String) {
        if (valid(code)) codes.trySend(code)
    }

    internal fun start(name: String) {
        codes.tryReceive()          // drop a code left over from an earlier attempt
        _waiting.value = name
    }

    internal fun end() { _waiting.value = null }
}
