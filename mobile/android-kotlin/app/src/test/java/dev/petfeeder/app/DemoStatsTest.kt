package dev.petfeeder.app

import dev.petfeeder.app.core.Analytics
import dev.petfeeder.app.transport.DemoTransport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Demo mode must fill every part of the statistics page (14/30-day ranges, fed bars, meal hours). */
class DemoStatsTest {
    @Test fun thirtyDaysOfDemoDataFillTheStatisticsPage() = runTest {
        val demo = DemoTransport()
        val to = System.currentTimeMillis() / 1000 + 1
        val records = demo.logs(to - 30 * 86400L, to)
        val days = Analytics.dailySummaries(records, demo.events())
        assertTrue("about 30 days, got ${days.size}", days.size in 30..31)
        val stats = Analytics.periodStats(days)!!
        assertTrue("fed numbers present", stats.totalDispensedG > 0)
        assertTrue("eaten share is plausible: ${stats.eatenPct}", stats.eatenPct!! in 30..110)
        val eaten = days.dropLast(1).map { it.eatenG }
        assertTrue("appetite varies between days", eaten.max() - eaten.min() > 10)
        val hours = Analytics.mealHours(Analytics.detectMeals(records))
        assertEquals("meals only after the 07:00 and 18:00 feeds", 0, hours.withIndex().filter { it.index !in 7..9 && it.index !in 18..20 }.sumOf { it.value })
        assertNotNull(Analytics.daysUntilEmpty(records, 250))
    }
}
