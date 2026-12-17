package dev.daniel.minihub.apps.calories

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.daniel.minihub.core.ChoiceRow
import dev.daniel.minihub.core.MiniTopBar
import dev.daniel.minihub.core.rememberToday
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/** Analysis window, always ending today. [days] null = everything since the first entry. */
private enum class Window(val label: String, val days: Long?) {
    D14("14 d", 14), D30("30 d", 30), D90("90 d", 90), ALL("All", null),
}

private val LongDate = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault())

@Composable
fun CalorieAnalysisScreen(repo: CalorieRepo, onBack: () -> Unit) {
    val context = LocalContext.current
    val today = rememberToday()
    var window by remember { mutableStateOf(Window.D30) }
    val kcal = repo.allKcal()
    val weights = repo.allWeights()
    val firstDay = (kcal.keys + weights.keys).minOrNull()
    val from = when (val d = window.days) {
        null -> firstDay ?: today
        else -> today.minusDays(d - 1)
    }
    // Today's kcal are still being logged → kcal stats run through yesterday; weight includes today.
    val r = CalorieAnalysis.analyze(kcal, weights, from, today, repo.limit, repo.weightGoal, kcalThrough = today.minusDays(1))
    // Rolling 3-week estimate, independent of the chosen window (shows recent stalls/changes).
    val recent = CalorieAnalysis.recent(kcal, weights, today)

    fun share() {
        val text = CalorieAnalysis.exportText(kcal, weights, repo.limit, repo.weightGoal, r, recent)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Calories & weight export $today")
            .putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, "Export data"))
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        MiniTopBar("Analysis", onBack) {
            TextButton(onClick = { share() }, enabled = firstDay != null) { Text("Share ↗") }
        }
        ChoiceRow(Window.entries, window, { it.label }, { window = it })
        Text(
            "${from.format(LongDate)} – ${today.format(LongDate)} · ${r.days} days",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            if (firstDay == null) {
                Text("No data yet.", modifier = Modifier.padding(vertical = 16.dp))
                return@Column
            }

            Section("Energy balance")
            Stat(
                "Maintenance (est.)",
                r.maintenance?.let { "≈ $it kcal" } ?: "–",
                r.maintenance?.let { "Ø intake ${r.kcalAvg} − weight trend × 7700 kcal/kg" } ?: r.maintenanceMissing,
            )
            Stat(
                "Maintenance, last ${CalorieAnalysis.RECENT_DAYS} d",
                recent.maintenance?.let { "≈ $it kcal" } ?: "–",
                recent.maintenance?.let { "Ø intake ${recent.kcalAvg} · trend ${recent.trend?.let { t -> CalorieAnalysis.signed(t.kgPerWeek) } ?: "–"} kg/week" }
                    ?: recent.maintenanceMissing,
            )
            r.maintenance?.let { m ->
                val bal = (r.kcalAvg ?: m) - m
                Stat("Daily balance", "${if (bal > 0) "+" else if (bal < 0) "−" else "±"}${kotlin.math.abs(bal)} kcal", null)
            }

            Section("Weight")
            Stat(
                "Current (Ø 7 d)",
                r.weightAvg7?.let { "${CalorieAnalysis.fmt1(it)} kg" } ?: "–",
                if (r.weightAvg7 != null) "mean of the weigh-ins in the last 7 days" else "no weigh-in in the last 7 days",
            )
            Stat(
                "Trend",
                r.trend?.let { "${CalorieAnalysis.signed(it.kgPerWeek)} kg/week" } ?: "–",
                r.trend?.let { "${CalorieAnalysis.fmt1(it.fromKg)} → ${CalorieAnalysis.fmt1(it.toKg)} kg · robust line, single outliers don't tilt it" }
                    ?: "needs ≥ ${CalorieAnalysis.TREND_MIN_WEIGHINS} weigh-ins over ≥ ${CalorieAnalysis.TREND_MIN_SPAN_DAYS} days",
            )
            Stat(
                "Weigh-ins",
                "${r.weighIns}",
                if (r.weightFirst != null && r.weightLast != null)
                    "${CalorieAnalysis.fmt1(r.weightFirst.second)} kg (${r.weightFirst.first.format(LongDate)}) → " +
                        "${CalorieAnalysis.fmt1(r.weightLast.second)} kg (${r.weightLast.first.format(LongDate)})"
                else null,
            )
            repo.weightGoal?.let { g ->
                Stat(
                    "Goal ${CalorieAnalysis.fmt1(g)} kg",
                    when {
                        r.goalReached -> "reached"
                        r.goalDate != null -> r.goalDate.format(LongDate)
                        else -> "–"
                    },
                    when {
                        r.goalReached -> null
                        r.goalDate != null -> "at the current trend"
                        r.trend != null -> "trend isn't moving toward the goal"
                        else -> null
                    },
                )
            }

            Section("Intake")
            Stat("Logged days", "${r.kcalDays} / ${r.kcalWindowDays}", "${(r.coverage * 100).roundToInt()} % coverage · today not counted")
            Stat("Ø per logged day", r.kcalAvg?.let { "$it kcal" } ?: "–", r.kcalMedian?.let { "median $it" })
            if (r.kcalMin != null) Stat("Range", "${r.kcalMin} – ${r.kcalMax} kcal", null)
            r.overLimitDays?.let { Stat("Over limit", "$it days", "limit ${repo.limit}") }

            Section("By weekday (Ø kcal)")
            WeekdayBars(r)

            Spacer(Modifier.height(16.dp))
            Text(
                "Today's kcal are left out of the stats until the day is over. Estimates assume unlogged days look like logged ones. Water and glycogen make " +
                    "short windows noisy – 30 days or more give steadier numbers. " +
                    "Share ↗ exports all data as CSV text (e.g. to paste into a chat).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(12.dp))
    Text(title, style = MaterialTheme.typography.titleSmall, color = CalorieApp.accent)
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
}

@Composable
private fun Stat(label: String, value: String, note: String?) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(label, modifier = Modifier.weight(1f))
            Text(value, fontWeight = FontWeight.Bold)
        }
        if (note != null) {
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Horizontal bars per weekday, scaled to the highest weekday mean. */
@Composable
private fun WeekdayBars(r: CalorieAnalysis.Result) {
    val max = r.weekdayAvg.values.filterNotNull().maxOrNull() ?: 0
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        r.weekdayAvg.forEach { (dow, v) ->
            Row(Modifier.fillMaxWidth().height(22.dp)) {
                Text(dow.getDisplayName(TextStyle.SHORT, Locale.getDefault()), modifier = Modifier.width(44.dp))
                val frac = if (v == null || max == 0) 0f else v.toFloat() / max
                Row(Modifier.weight(1f)) {
                    if (frac > 0f) {
                        Box(Modifier.weight(frac).fillMaxSize().padding(vertical = 3.dp).background(CalorieApp.accent))
                    }
                    if (frac < 1f) Spacer(Modifier.weight(1f - frac))
                }
                Text(v?.toString() ?: "–", textAlign = TextAlign.End, modifier = Modifier.width(56.dp))
            }
        }
    }
}
