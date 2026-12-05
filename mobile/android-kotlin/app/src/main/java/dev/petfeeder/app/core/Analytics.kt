// Habit analytics: computed on the phone, never on the ESP32 (plan.md Phase 7).
// Port of frontend/src/lib/analytics.ts; spec in docs/analytics.md. Must pass the shared fixtures.
package dev.petfeeder.app.core

import dev.petfeeder.app.model.FeederEvent
import dev.petfeeder.app.model.LogRecord
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.floor
import kotlin.math.roundToInt

@Serializable
data class Meal(val start: Long, val end: Long, val eatenG: Double, val durationMin: Double)

@Serializable
data class DaySummary(val day: String, val dispensedG: Double, val eatenG: Double, val meals: Int, val leftoverG: Double)

enum class Appetite { LOW, HIGH }

/** Totals and averages over the days shown on the statistics page. Averages leave out today (still running). */
data class PeriodStats(
    val days: Int,
    val totalDispensedG: Double,
    val totalEatenG: Double,
    val avgEatenG: Double,        // per full day
    val avgMeals: Double,         // per full day
    val avgLeftoverG: Double,     // end-of-day bowl weight
    val eatenPct: Int?,           // eaten / dispensed over the period; null when nothing was dispensed
    val todayEatenG: Double,
    val todayVsAvgPct: Int?,      // today so far vs. the daily average; null without a baseline
)

object Analytics {
    const val MIN_DROP_G = 2.0
    const val GAP_MIN = 10
    const val MIN_MEAL_G = 3.0

    fun detectMeals(records: List<LogRecord>): List<Meal> {
        val samples = records.filter { it.type != "event" }.sortedBy { it.ts }
        val meals = mutableListOf<MutableMeal>()
        var cur: MutableMeal? = null
        for (i in 1 until samples.size) {
            val prev = samples[i - 1]
            val s = samples[i]
            val drop = prev.bowlG - s.bowlG
            if (drop < MIN_DROP_G) continue
            val open = cur
            if (open != null && s.ts - open.end <= GAP_MIN * 60) {
                open.end = s.ts
                open.eaten += drop
            } else {
                open?.let(meals::add)
                cur = MutableMeal(prev.ts, s.ts, drop)
            }
        }
        cur?.let(meals::add)
        return meals.filter { it.eaten >= MIN_MEAL_G }
            .map { Meal(it.start, it.end, round1(it.eaten), round1((it.end - it.start) / 60.0)) }
    }

    fun dailySummaries(records: List<LogRecord>, events: List<FeederEvent>, tzOffsetMin: Int = 7 * 60): List<DaySummary> {
        val zone = ZoneOffset.ofTotalSeconds(tzOffsetMin * 60)
        fun localDay(ts: Long) = Instant.ofEpochSecond(ts).atOffset(zone).toLocalDate().toString()
        val days = linkedMapOf<String, MutableDay>()
        fun get(d: String) = days.getOrPut(d) { MutableDay(d) }

        for (e in events) {
            if (e.type == "feed_done") {
                get(localDay(e.ts)).dispensed += e.data["dispensed_g"]?.jsonPrimitive?.doubleOrNull ?: 0.0
            }
        }
        for (m in detectMeals(records)) {
            val d = get(localDay(m.start))
            d.eaten += m.eatenG
            d.meals += 1
        }
        for (r in records.sortedBy { it.ts }) get(localDay(r.ts)).leftover = r.bowlG
        return days.values
            .map { DaySummary(it.day, round1(it.dispensed), round1(it.eaten), it.meals, round1(it.leftover)) }
            .sortedBy { it.day }
    }

    /** Least-squares fit of hopper distance over days → days until `emptyMm`; null if not falling. */
    fun daysUntilEmpty(records: List<LogRecord>, emptyMm: Int): Double? {
        val pts = records.filter { it.hopperMm > 0 }.map { it.ts / 86400.0 to it.hopperMm.toDouble() }
        if (pts.size < 2) return null
        val mx = pts.sumOf { it.first } / pts.size
        val my = pts.sumOf { it.second } / pts.size
        val sxy = pts.sumOf { (it.first - mx) * (it.second - my) }
        val sxx = pts.sumOf { (it.first - mx) * (it.first - mx) }
        if (sxx == 0.0) return null
        val slope = sxy / sxx            // mm per day; the distance GROWS as food is used
        if (slope <= 0) return null
        return round1(maxOf(0.0, (emptyMm - pts.last().second) / slope))
    }

    /** Today's intake vs. the median of the previous up to 7 days (needs ≥ 4 days): ±30 %. */
    fun appetiteAlert(days: List<DaySummary>): Appetite? {
        if (days.size < 4) return null
        val today = days.last().eatenG
        val prev = days.dropLast(1).takeLast(7).map { it.eatenG }.sorted()
        val median = prev[floor(prev.size / 2.0).toInt()]
        if (median <= 0) return null
        return when {
            today < median * 0.7 -> Appetite.LOW
            today > median * 1.3 -> Appetite.HIGH
            else -> null
        }
    }

    /** Statistics-page numbers (app only; the web page shows the raw days). Null when there are no days. */
    fun periodStats(days: List<DaySummary>): PeriodStats? {
        if (days.isEmpty()) return null
        val full = if (days.size > 1) days.dropLast(1) else days
        val dispensed = days.sumOf { it.dispensedG }
        val eaten = days.sumOf { it.eatenG }
        val avgEaten = full.sumOf { it.eatenG } / full.size
        val today = days.last().eatenG
        return PeriodStats(
            days = days.size,
            totalDispensedG = round1(dispensed),
            totalEatenG = round1(eaten),
            avgEatenG = round1(avgEaten),
            avgMeals = round1(full.sumOf { it.meals }.toDouble() / full.size),
            avgLeftoverG = round1(full.sumOf { it.leftoverG } / full.size),
            eatenPct = if (dispensed > 0) (eaten / dispensed * 100).roundToInt() else null,
            todayEatenG = today,
            todayVsAvgPct = if (days.size > 1 && avgEaten > 0) ((today - avgEaten) / avgEaten * 100).roundToInt() else null,
        )
    }

    /** How many meals started in each local hour (0–23): when the pet usually eats. */
    fun mealHours(meals: List<Meal>, tzOffsetMin: Int = 7 * 60): List<Int> {
        val zone = ZoneOffset.ofTotalSeconds(tzOffsetMin * 60)
        val counts = IntArray(24)
        for (m in meals) counts[Instant.ofEpochSecond(m.start).atOffset(zone).hour]++
        return counts.toList()
    }

    /** Same rounding as JavaScript's Math.round(x * 10) / 10 (half rounds up, also for negatives). */
    internal fun round1(x: Double): Double = floor(x * 10 + 0.5) / 10

    private class MutableMeal(val start: Long, var end: Long, var eaten: Double)
    private class MutableDay(val day: String, var dispensed: Double = 0.0, var eaten: Double = 0.0, var meals: Int = 0, var leftover: Double = 0.0)
}

