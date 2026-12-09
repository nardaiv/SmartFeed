package dev.petfeeder.app.core

import dev.petfeeder.app.model.Status

/** What the dashboard says about the battery: never a made-up number. */
data class BatteryText(val text: String, val warn: Boolean)

fun batteryText(s: Status): BatteryText = when {
    s.battery == false -> BatteryText("No battery (powered by USB)", false)
    s.vbatMv > 2500 -> BatteryText("%.2f V".format(s.vbatMv / 1000.0), s.vbatMv < 3400)
    s.battery == true -> BatteryText("Waiting for a reading", false)
    else -> BatteryText("Not reported by this firmware", false)   // firmware older than the battery setting
}

enum class Freshness { Live, Slow, Stale }

/** "Live" while updates keep arriving; otherwise how long ago the last one was. */
fun freshness(ageS: Long): Pair<String, Freshness> = when {
    ageS <= 5 -> "Live" to Freshness.Live
    ageS < 90 -> "Updated $ageS s ago" to (if (ageS <= 20) Freshness.Slow else Freshness.Stale)
    else -> "Updated ${Math.round(ageS / 60.0)} min ago" to Freshness.Stale
}

private val FEEDING = setOf("prechime", "opening", "dispensing", "closing", "settle")

/** (grams so far, target) while a feed is running, else null. */
fun feedProgress(s: Status): Pair<Double, Double>? =
    if (s.feeder in FEEDING && s.feedTargetG > 0) minOf(s.feedDispensedG, s.feedTargetG) to s.feedTargetG else null
