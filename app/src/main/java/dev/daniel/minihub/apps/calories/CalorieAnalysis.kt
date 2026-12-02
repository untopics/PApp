package dev.daniel.minihub.apps.calories

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure analysis of the calorie + weight data (no Android dependencies, unit-tested).
 *
 * Conventions:
 * - A day without a kcal entry is "not logged", never 0 kcal (the repo drops 0 values).
 * - kcal stats stop at [analyze]'s `kcalThrough` (the screen passes yesterday): today is still
 *   being logged, so its partial total would pull the averages down and count as a gap.
 * - Weight trend = least-squares line through the weigh-ins in the window (kg/day → kg/week).
 * - Maintenance estimate = mean logged intake − trend × [KCAL_PER_KG] per day. It assumes the
 *   unlogged days look like the logged ones, so it's only shown with enough coverage.
 */
object CalorieAnalysis {
    /** Energy density of body-weight change commonly used for estimates. */
    const val KCAL_PER_KG = 7700f

    /** Minimum data for a weight trend / a maintenance estimate. */
    const val TREND_MIN_WEIGHINS = 3
    const val TREND_MIN_SPAN_DAYS = 7
    const val TDEE_MIN_WEIGHINS = 6
    /** First to last weigh-in; must stay below the shortest window (14 d → max span 13). */
    const val TDEE_MIN_SPAN_DAYS = 10
    const val TDEE_MIN_COVERAGE = 0.7f

    data class Trend(
        val kgPerWeek: Float,
        /** Trend line value at the first / last day of the window. */
        val fromKg: Float,
        val toKg: Float,
    )

    data class Result(
        val from: LocalDate,
        val to: LocalDate,
        val days: Int,
        /** Days counted for kcal (the window minus an unfinished today). */
        val kcalWindowDays: Int,
        val kcalDays: Int,
        val kcalAvg: Int?,
        val kcalMedian: Int?,
        val kcalMin: Int?,
        val kcalMax: Int?,
        /** Logged days above the limit (null without a limit). */
        val overLimitDays: Int?,
        /** Mean kcal per weekday (Mon..Sun), null where nothing was logged. */
        val weekdayAvg: Map<DayOfWeek, Int?>,
        val weighIns: Int,
        val weightFirst: Pair<LocalDate, Float>?,
        val weightLast: Pair<LocalDate, Float>?,
        val trend: Trend?,
        /** Estimated maintenance kcal/day; null if the data isn't sufficient. */
        val maintenance: Int?,
        /** Why [maintenance] is null (for display); null if it was computed. */
        val maintenanceMissing: String?,
        /** Date the trend line reaches the goal; null without goal/trend or when moving away. */
        val goalDate: LocalDate?,
        /** Goal already reached by the trend line at [to]. */
        val goalReached: Boolean,
    ) {
        val coverage: Float get() = if (kcalWindowDays == 0) 0f else kcalDays.toFloat() / kcalWindowDays
    }

    fun analyze(
        kcal: Map<LocalDate, Int>,
        weights: Map<LocalDate, Float>,
        from: LocalDate,
        to: LocalDate,
        limit: Int? = null,
        goal: Float? = null,
        kcalThrough: LocalDate = to,
    ): Result {
        val days = (ChronoUnit.DAYS.between(from, to) + 1).toInt().coerceAtLeast(0)
        val kcalEnd = if (kcalThrough.isAfter(to)) to else kcalThrough
        val kcalWindowDays = (ChronoUnit.DAYS.between(from, kcalEnd) + 1).toInt().coerceAtLeast(0)
        fun inRange(d: LocalDate) = !d.isBefore(from) && !d.isAfter(to)

        val k = kcal.filter { inRange(it.key) && !it.key.isAfter(kcalEnd) && it.value > 0 }
        val vals = k.values.sorted()
        val avg = if (vals.isEmpty()) null else (vals.sum().toFloat() / vals.size).roundToInt()
        val median = when {
            vals.isEmpty() -> null
            vals.size % 2 == 1 -> vals[vals.size / 2]
            else -> ((vals[vals.size / 2 - 1] + vals[vals.size / 2]) / 2f).roundToInt()
        }
        val weekday = DayOfWeek.entries.associateWith { dow ->
            val v = k.filter { it.key.dayOfWeek == dow }.values
            if (v.isEmpty()) null else (v.sum().toFloat() / v.size).roundToInt()
        }

        val w = weights.filter { inRange(it.key) }.toSortedMap()
        val first = w.entries.firstOrNull()?.let { it.key to it.value }
        val last = w.entries.lastOrNull()?.let { it.key to it.value }
        val span = if (first != null && last != null) ChronoUnit.DAYS.between(first.first, last.first).toInt() else 0

        val trend = if (w.size >= TREND_MIN_WEIGHINS && span >= TREND_MIN_SPAN_DAYS) {
            val (slope, intercept) = regression(w.map { ChronoUnit.DAYS.between(from, it.key).toFloat() to it.value })
            Trend(slope * 7f, intercept, intercept + slope * (days - 1))
        } else null

        val coverage = if (kcalWindowDays == 0) 0f else k.size.toFloat() / kcalWindowDays
        val missing = when {
            avg == null -> "no kcal logged"
            w.size < TDEE_MIN_WEIGHINS || span < TDEE_MIN_SPAN_DAYS ->
                "needs ≥ $TDEE_MIN_WEIGHINS weigh-ins over ≥ $TDEE_MIN_SPAN_DAYS days"
            coverage < TDEE_MIN_COVERAGE -> "needs kcal on ≥ ${(TDEE_MIN_COVERAGE * 100).roundToInt()} % of days"
            trend == null -> "no weight trend"
            else -> null
        }
        val maintenance = if (missing == null && avg != null && trend != null) {
            (avg - trend.kgPerWeek / 7f * KCAL_PER_KG).roundToInt()
        } else null

        var goalDate: LocalDate? = null
        var reached = false
        if (goal != null && trend != null && last != null) {
            val diff = goal - trend.toKg // what's left from the trend line at [to]
            val perDay = trend.kgPerWeek / 7f
            if (abs(diff) < 0.05f || (first != null && (first.second - goal) * (trend.toKg - goal) <= 0f)) {
                reached = true
            } else if (perDay != 0f && diff / perDay > 0f) {
                val daysLeft = diff / perDay
                if (daysLeft < 365 * 5) goalDate = to.plusDays(daysLeft.roundToInt().toLong())
            }
        }

        return Result(
            from = from, to = to, days = days, kcalWindowDays = kcalWindowDays,
            kcalDays = k.size, kcalAvg = avg, kcalMedian = median,
            kcalMin = vals.firstOrNull(), kcalMax = vals.lastOrNull(),
            overLimitDays = limit?.let { l -> vals.count { it > l } },
            weekdayAvg = weekday,
            weighIns = w.size, weightFirst = first, weightLast = last,
            trend = trend,
            maintenance = maintenance, maintenanceMissing = missing,
            goalDate = goalDate, goalReached = reached,
        )
    }

    /** Least squares y = intercept + slope·x. */
    internal fun regression(points: List<Pair<Float, Float>>): Pair<Float, Float> {
        val n = points.size
        val mx = points.sumOf { it.first.toDouble() } / n
        val my = points.sumOf { it.second.toDouble() } / n
        var sxy = 0.0
        var sxx = 0.0
        for ((x, y) in points) {
            sxy += (x - mx) * (y - my)
            sxx += (x - mx) * (x - mx)
        }
        val slope = if (sxx == 0.0) 0.0 else sxy / sxx
        return slope.toFloat() to (my - slope * mx).toFloat()
    }

    /**
     * Plain-text export: a short header (settings + summary) and all data as CSV,
     * meant to be pasted into a chat for further analysis. Empty cell = not logged.
     */
    fun exportText(
        kcal: Map<LocalDate, Int>,
        weights: Map<LocalDate, Float>,
        limit: Int?,
        goal: Float?,
        summary: Result?,
    ): String = buildString {
        appendLine("# Mini Hub · Calories & weight export")
        appendLine("# Empty kcal = day not logged (not 0 kcal). Weight in kg, max one weigh-in per day.")
        limit?.let { appendLine("# Daily kcal limit: $it") }
        goal?.let { appendLine("# Weight goal: ${fmt1(it)} kg") }
        summary?.let { r ->
            appendLine("# Summary ${r.from} – ${r.to} (${r.days} days):")
            if (r.kcalWindowDays < r.days) appendLine("#   kcal stats exclude today (${r.to}, still being logged)")
            appendLine("#   kcal logged on ${r.kcalDays} of ${r.kcalWindowDays} days, Ø ${r.kcalAvg ?: "–"}, median ${r.kcalMedian ?: "–"}")
            appendLine("#   weigh-ins ${r.weighIns}" + (r.trend?.let { ", trend ${signed(it.kgPerWeek)} kg/week" } ?: ""))
            r.maintenance?.let { appendLine("#   estimated maintenance ≈ $it kcal/day") }
        }
        appendLine("date,weekday,kcal,weight_kg")
        val dates = (kcal.keys + weights.keys).toSortedSet()
        if (dates.isNotEmpty()) {
            var d = dates.first()
            val end = dates.last()
            while (!d.isAfter(end)) {
                val kc = kcal[d]?.takeIf { it > 0 }?.toString() ?: ""
                val kg = weights[d]?.let { fmt1(it) } ?: ""
                appendLine("$d,${d.dayOfWeek.name.take(3)},$kc,$kg")
                d = d.plusDays(1)
            }
        }
    }

    internal fun fmt1(v: Float): String = String.format(java.util.Locale.ROOT, "%.1f", v)
    internal fun signed(v: Float): String = String.format(java.util.Locale.ROOT, "%+.2f", v)
}
