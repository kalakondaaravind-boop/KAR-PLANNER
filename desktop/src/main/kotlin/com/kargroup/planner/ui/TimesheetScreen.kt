package com.kargroup.planner.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kargroup.planner.data.TaskEntity
import com.kargroup.planner.desktop.TimeCalc
import com.kargroup.planner.desktop.TimeEntry
import com.kargroup.planner.ui.components.DepthCard
import com.kargroup.planner.ui.components.OutlinedTextField
import com.kargroup.planner.ui.components.Text
import com.kargroup.planner.ui.theme.KarColors
import com.kargroup.planner.util.Ist
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

private val IST_ZONE: ZoneId = ZoneId.of("Asia/Kolkata")

/** Start/stop timer on an activity (or any label), today / this week totals, CSV for Excel. */
@Composable
fun TimesheetScreen(
    entries: List<TimeEntry>,
    tasks: List<TaskEntity>,
    onStart: (String?, String) -> Unit,
    onStop: () -> Unit,
    onAddManual: (String?, String, Long, Int) -> Unit,
    onDelete: (String) -> Unit,
    onExportCsv: (String) -> Unit,
    ratePerHour: Double,
    currency: String,
    onRate: (Double) -> Unit,
    alertMinutes: Int,
) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    var label by remember { mutableStateOf("") }
    var pickedTask by remember { mutableStateOf<TaskEntity?>(null) }
    var query by remember { mutableStateOf("") }
    var minutes by remember { mutableStateOf("30") }
    var rateText by remember { mutableStateOf(if (ratePerHour > 0) ratePerHour.toString().removeSuffix(".0") else "") }
    val running = entries.firstOrNull { it.end == null }
    val today = Ist.today()
    val weekStart = today.minusDays((today.dayOfWeek.value - 1).toLong())
    val todayMin = TimeCalc.minutesOn(entries, today, IST_ZONE, now)
    val weekMin = (0..6).sumOf { TimeCalc.minutesOn(entries, weekStart.plusDays(it.toLong()), IST_ZONE, now) }
    val matches = remember(query, tasks) {
        if (query.length < 2) emptyList() else tasks.filter { !it.done && it.text.contains(query, ignoreCase = true) }.take(5)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Time tracking", style = MaterialTheme.typography.headlineSmall, color = KarColors.Navy)
                Text("Start a timer on an activity, or log time by hand. Totals for today and this week.", style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
            }
            OutlinedButton(onClick = { onExportCsv(TimeCalc.csv(entries, IST_ZONE, ratePerHour)) }, enabled = entries.isNotEmpty()) { Text("Export for Excel") }
        }
        DepthCard(Modifier.fillMaxWidth(), elevation = 2.dp) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (running != null) {
                    val sec = ((now - running.start) / 1000).coerceAtLeast(0)
                    Text("Running: ${running.label}", style = MaterialTheme.typography.titleSmall, color = KarColors.Navy)
                    Text("%02d:%02d:%02d".format(sec / 3600, sec % 3600 / 60, sec % 60), style = MaterialTheme.typography.headlineMedium, color = KarColors.SkyDeep, fontWeight = FontWeight.Bold)
                    Button(onClick = onStop) { Text("Stop") }
                } else {
                    Text("Start a timer", style = MaterialTheme.typography.titleSmall, color = KarColors.Navy)
                    OutlinedTextField(query, { query = it; pickedTask = null }, label = { Text("Find an activity (type 2+ letters) or write what you are doing") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    matches.forEach { t ->
                        TextButton(onClick = { pickedTask = t; query = t.text }) { Text(t.text.take(90)) }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { onStart(pickedTask?.id, pickedTask?.text ?: query); query = ""; pickedTask = null }, enabled = query.isNotBlank()) { Text("Start") }
                        Spacer(Modifier.width(16.dp))
                        OutlinedTextField(minutes, { minutes = it }, label = { Text("Minutes") }, singleLine = true, modifier = Modifier.width(110.dp))
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { val m = minutes.trim().toIntOrNull() ?: 0; if (m > 0) { onAddManual(pickedTask?.id, pickedTask?.text ?: query, now - m * 60_000L, m); query = ""; pickedTask = null } },
                            enabled = query.isNotBlank() && (minutes.trim().toIntOrNull() ?: 0) > 0,
                        ) { Text("Log time now") }
                    }
                }
            }
        }
        if (running != null && (now - running.start) / 60_000 >= alertMinutes) {
            Text("This timer has been running for ${TimeCalc.hm((now - running.start) / 60_000)} – stop it if you are done.", style = MaterialTheme.typography.labelLarge, color = KarColors.Red)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("Today", TimeCalc.hm(todayMin) + if (ratePerHour > 0) "  ·  $currency${"%,.0f".format(TimeCalc.cost(todayMin, ratePerHour))}" else "", Modifier.weight(1f))
            Stat("This week", TimeCalc.hm(weekMin) + if (ratePerHour > 0) "  ·  $currency${"%,.0f".format(TimeCalc.cost(weekMin, ratePerHour))}" else "", Modifier.weight(1f))
            Stat("Entries", entries.size.toString(), Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Billing rate per hour ($currency)", style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(rateText, { v -> rateText = v.filter { c -> c.isDigit() || c == '.' }; onRate(rateText.toDoubleOrNull() ?: 0.0) }, singleLine = true, modifier = Modifier.width(120.dp))
            Text("   0 = do not show amounts", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
        }
        val logged = remember(entries, now / 60_000) { TimeCalc.byTask(entries, now) }
        val budgets = tasks.filter { it.estimatedMinutes != null && (logged[it.id] ?: 0L) > 0 }.sortedByDescending { (logged[it.id] ?: 0L).toDouble() / it.estimatedMinutes!! }.take(8)
        if (budgets.isNotEmpty()) {
            Text("Time against estimate", style = MaterialTheme.typography.labelLarge, color = KarColors.Navy)
            budgets.forEach { t ->
                val l = logged[t.id] ?: 0L
                val est = t.estimatedMinutes!!.toLong()
                val pct = (l * 100 / est.coerceAtLeast(1)).toInt()
                Text("${t.text.take(60)}  ·  ${TimeCalc.hm(l)} of ${TimeCalc.hm(est)} ($pct%)" + (if (l > est) "  ·  OVER BY ${TimeCalc.hm(l - est)}" else ""), style = MaterialTheme.typography.bodySmall, color = if (l > est) KarColors.Red else KarColors.Ink)
            }
        }
        val byLabel = remember(entries, now / 60_000) { TimeCalc.byLabel(entries, now).take(6) }
        if (byLabel.isNotEmpty()) {
            Text("Most time spent on", style = MaterialTheme.typography.labelLarge, color = KarColors.Navy)
            byLabel.forEach { (l, m) -> Text("${TimeCalc.hm(m)}  ·  ${l.take(80)}", style = MaterialTheme.typography.bodySmall, color = KarColors.Ink) }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
            if (entries.isEmpty()) item { Text("Nothing logged yet.", color = KarColors.Slate) }
            items(entries.sortedByDescending { it.start }.take(100)) { e ->
                val s = Instant.ofEpochMilli(e.start).atZone(IST_ZONE)
                DepthCard(Modifier.fillMaxWidth(), elevation = 1.dp) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(e.label, style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
                            Text("${s.toLocalDate()} ${"%02d:%02d".format(s.hour, s.minute)}", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                        }
                        Text(if (e.end == null) "running" else TimeCalc.hm(e.minutes(now)) + if (ratePerHour > 0) "  ·  $currency${"%,.0f".format(TimeCalc.cost(e.minutes(now), ratePerHour))}" else "", style = MaterialTheme.typography.labelLarge, color = KarColors.SkyDeep)
                        TextButton(onClick = { onDelete(e.id) }) { Text("Delete") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    DepthCard(modifier, elevation = 2.dp) {
        Column(Modifier.padding(14.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = KarColors.Slate)
            Text(value, style = MaterialTheme.typography.titleLarge, color = KarColors.Navy, fontWeight = FontWeight.Bold)
        }
    }
}
