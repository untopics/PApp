package dev.daniel.minihub.apps.calories

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class CalorieAnalysisTest {
    private val to = LocalDate.of(2026, 11, 29)
    private val from = to.minusDays(27) // 28 days

    /** 28 days at 2000 kcal, weight falling exactly 0.5 kg/week, weighed every other day. */
    private val kcal = (0L until 28L).associate { from.plusDays(it) to 2000 }
    private val weights = (0L until 28L step 2).associate { from.plusDays(it) to (90f - 0.5f / 7f * it) }

    @Test
    fun trendAndMaintenance() {
        val r = CalorieAnalysis.analyze(kcal, weights, from, to)
        assertEquals(28, r.days)
        assertEquals(28, r.kcalDays)
        assertEquals(2000, r.kcalAvg)
        assertEquals(-0.5f, r.trend!!.kgPerWeek, 0.001f)
        assertEquals(90f, r.trend!!.fromKg, 0.01f)
        // 0.5 kg/week loss = 550 kcal/day deficit → maintenance 2550
        assertEquals(2550, r.maintenance)
        assertNull(r.maintenanceMissing)
    }

    @Test
    fun goalProjection() {
        val r = CalorieAnalysis.analyze(kcal, weights, from, to, goal = 85f)
        // trend at `to` = 90 − 0.5/7·27 ≈ 88.07; 3.07 kg left at 0.5/7 per day ≈ 43 days
        assertEquals(to.plusDays(43), r.goalDate)
        assertFalse(r.goalReached)

        val away = CalorieAnalysis.analyze(kcal, weights, from, to, goal = 95f)
        assertNull(away.goalDate)
        assertFalse(away.goalReached)

        val passed = CalorieAnalysis.analyze(kcal, weights, from, to, goal = 89f)
        assertTrue(passed.goalReached)
    }

    @Test
    fun unloggedDaysAreNotZero() {
        val sparse = kcal.filterKeys { it.dayOfMonth % 3 != 0 } + (from to 0)
        val r = CalorieAnalysis.analyze(sparse, weights, from, to, limit = 1500)
        assertEquals(2000, r.kcalAvg)
        assertTrue(r.kcalDays < 28)
        assertEquals(r.kcalDays, r.overLimitDays)
    }

    @Test
    fun maintenanceNeedsEnoughData() {
        val few = weights.entries.take(3).associate { it.key to it.value }
        val r = CalorieAnalysis.analyze(kcal, few, from, to)
        assertNull(r.maintenance)
        assertNotNull(r.maintenanceMissing)

        val lowCoverage = kcal.entries.take(10).associate { it.key to it.value }
        val r2 = CalorieAnalysis.analyze(lowCoverage, weights, from, to)
        assertNull(r2.maintenance)
        assertTrue(r2.maintenanceMissing!!.contains("%"))
    }

    @Test
    fun weekdayAndMedian() {
        val k = mapOf(
            LocalDate.of(2026, 11, 23) to 1000, // Mon
            LocalDate.of(2026, 11, 28) to 3000, // Sat
            LocalDate.of(2026, 11, 29) to 2000, // Sun
            LocalDate.of(2026, 11, 22) to 2500, // Sun
        )
        val r = CalorieAnalysis.analyze(k, emptyMap(), LocalDate.of(2026, 11, 23), to)
        assertEquals(7, r.days)
        assertEquals(1000, r.weekdayAvg[DayOfWeek.MONDAY])
        assertNull(r.weekdayAvg[DayOfWeek.TUESDAY])
        assertEquals(2000, r.weekdayAvg[DayOfWeek.SUNDAY]) // 22 Nov is outside the window
        assertEquals(2000, r.kcalMedian)
        assertNull(r.trend)
    }

    @Test
    fun exportListsEveryDayWithGaps() {
        val k = mapOf(LocalDate.of(2026, 11, 1) to 1800, LocalDate.of(2026, 11, 3) to 2100)
        val w = mapOf(LocalDate.of(2026, 11, 2) to 88.25f)
        val text = CalorieAnalysis.exportText(k, w, limit = 2000, goal = 85f, summary = null)
        val lines = text.lines()
        assertTrue(lines.contains("# Daily kcal limit: 2000"))
        assertTrue(lines.contains("# Weight goal: 85.0 kg"))
        val csv = lines.dropWhile { it != "date,weekday,kcal,weight_kg" }.filter { it.isNotEmpty() }
        assertEquals(
            listOf("date,weekday,kcal,weight_kg", "2026-11-01,SUN,1800,", "2026-11-02,MON,,88.3", "2026-11-03,TUE,2100,"),
            csv,
        )
    }

    @Test
    fun fourteenDayWindowCanEstimateMaintenance() {
        // Regression: the span rule (≥ 14 days between weigh-ins) was unreachable in a 14-day window.
        val f = to.minusDays(13)
        val k = (0L until 14L).associate { f.plusDays(it) to 2200 }
        val w = (0L until 14L step 2).associate { f.plusDays(it) to 82f } + (to to 82f)
        val r = CalorieAnalysis.analyze(k, w, f, to)
        assertEquals(2200, r.maintenance)
    }

    @Test
    fun todayIsLeftOutOfKcalStats() {
        val f = to.minusDays(13)
        val k = (0L until 13L).associate { f.plusDays(it) to 2000 } + (to to 300) // today: breakfast only
        val r = CalorieAnalysis.analyze(k, weights, f, to, kcalThrough = to.minusDays(1))
        assertEquals(14, r.days)
        assertEquals(13, r.kcalWindowDays)
        assertEquals(13, r.kcalDays)
        assertEquals(1f, r.coverage, 0.001f)
        assertEquals(2000, r.kcalAvg)
    }
}
