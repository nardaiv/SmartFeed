package dev.petfeeder.app

import dev.petfeeder.app.core.Analytics
import dev.petfeeder.app.core.Appetite
import dev.petfeeder.app.core.DaySummary
import dev.petfeeder.app.core.Meal
import dev.petfeeder.app.model.FeederEvent
import dev.petfeeder.app.model.LogRecord
import dev.petfeeder.app.model.ProtocolJson
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The SAME fixture the web app's vitest uses (frontend/src/lib/__fixtures__): both clients must agree. */
class AnalyticsFixtureTest {
    @Serializable
    data class Expected(val meals: List<Meal>, val days: List<DaySummary>)

    @Serializable
    data class Fixture(
        val tzOffsetMin: Int,
        val emptyMm: Int,
        val records: List<LogRecord>,
        val events: List<FeederEvent>,
        val expected: Expected,
    )

    private val fixture: Fixture = run {
        val dir = System.getProperty("fixtures.dir") ?: error("fixtures.dir not set (run through Gradle)")
        ProtocolJson.decodeFromString(File(dir, "one-day.json").readText())
    }

    @Test fun detectsMeals() = assertEquals(fixture.expected.meals, Analytics.detectMeals(fixture.records))

    @Test fun summarisesDaysInLocalTime() =
        assertEquals(fixture.expected.days, Analytics.dailySummaries(fixture.records, fixture.events, fixture.tzOffsetMin))

    @Test fun estimatesDaysUntilEmpty() {
        val d = Analytics.daysUntilEmpty(fixture.records, fixture.emptyMm)
        assertTrue("got $d", d != null && d > 0)
    }

    @Test fun appetiteAgainstWeeklyMedian() {
        val week = listOf(40.0, 41.0, 39.0, 40.0, 42.0, 40.0, 41.0).mapIndexed { i, g -> DaySummary("d$i", 60.0, g, 2, 0.0) }
        assertEquals(Appetite.LOW, Analytics.appetiteAlert(week + DaySummary("today", 60.0, 20.0, 1, 40.0)))
        assertNull(Analytics.appetiteAlert(week + DaySummary("today", 60.0, 40.0, 2, 20.0)))
        assertNull(Analytics.appetiteAlert(week.take(3)))
    }

    @Test fun roundsLikeJavaScript() {
        assertEquals(0.3, Analytics.round1(0.25), 0.0)    // Math.round(2.5) = 3
        assertEquals(-0.2, Analytics.round1(-0.25), 0.0)  // Math.round(-2.5) = -2
    }
}
