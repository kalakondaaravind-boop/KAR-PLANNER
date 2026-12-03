package com.kargroup.planner.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kargroup.planner.data.MeetingMinuteEntity
import com.kargroup.planner.data.TaskEntity
import com.kargroup.planner.desktop.Bucket
import com.kargroup.planner.desktop.InsightsCalc
import com.kargroup.planner.ui.components.DepthCard
import com.kargroup.planner.ui.components.Text
import com.kargroup.planner.ui.theme.KarColors

/**
 * Management view of the planner: who is carrying what, how late things are, what is coming in the
 * next four weeks, and which records need cleaning up. Everything is worked out from the planner's own data.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InsightsScreen(
    tasks: List<TaskEntity>,
    meetings: List<MeetingMinuteEntity>,
    onOpenPerson: (String?) -> Unit,
    onNavigate: (Screen) -> Unit,
    onExportCsv: (String) -> Unit,
) {
    val ins = remember(tasks, meetings) { InsightsCalc.compute(tasks, meetings) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Insights", style = MaterialTheme.typography.headlineSmall, color = KarColors.Navy)
                Text("Owner scorecard, ageing, four-week forecast and data health", style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
            }
            TextButton(onClick = {
                val csv = buildString {
                    appendLine("Owner,Open,Overdue,Due in 7 days,Done in 30 days,On time % (90d),Avg days to close")
                    ins.owners.forEach { o ->
                        appendLine("\"${o.name}\",${o.open},${o.overdue},${o.dueThisWeek},${o.done30},${o.onTimePct ?: ""},${o.avgDaysToClose?.let { "%.1f".format(it) } ?: ""}")
                    }
                }
                onExportCsv(csv)
            }) { Text("Export scorecard (CSV)") }
        }

        // ------------------------------------------------------------- ageing
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp), maxItemsInEachRow = 2) {
            Card("Overdue by", "How late open activities are", Modifier.weight(1f)) { BucketBars(ins.overdueBuckets, KarColors.Red) }
            Card("Open for", "How long open activities have existed", Modifier.weight(1f)) { BucketBars(ins.ageBuckets, KarColors.Amber) }
        }

        // ---------------------------------------------------------- scorecard
        Card("Owner scorecard", "Closed on time and average days to close use the last 90 days", Modifier.fillMaxWidth()) {
            if (ins.owners.isEmpty()) Empty("No activities yet")
            else {
                HeaderRow(listOf("Owner" to 2.2f, "Open" to 0.8f, "Overdue" to 0.9f, "Due 7d" to 0.8f, "Done 30d" to 0.9f, "On time" to 0.9f, "Avg days" to 0.9f))
                ins.owners.forEach { o ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpenPerson(if (o.name == "UNASSIGNED") null else o.name) }.padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(o.name, Modifier.weight(2.2f), style = MaterialTheme.typography.labelLarge, color = KarColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Cell("${o.open}", 0.8f)
                        Cell("${o.overdue}", 0.9f, if (o.overdue > 0) KarColors.Red else KarColors.Slate, bold = o.overdue > 0)
                        Cell("${o.dueThisWeek}", 0.8f)
                        Cell("${o.done30}", 0.9f)
                        val pct = o.onTimePct
                        Cell(pct?.let { "$it%" } ?: "–", 0.9f, when { pct == null -> KarColors.Slate; pct >= 85 -> KarColors.Green; pct >= 60 -> KarColors.Amber; else -> KarColors.Red }, bold = pct != null)
                        Cell(o.avgDaysToClose?.let { "%.1f".format(it) } ?: "–", 0.9f)
                    }
                    HorizontalDivider(color = KarColors.Border)
                }
            }
        }

        // ----------------------------------------------------------- forecast
        Card("Four-week forecast", "Open activities by target week. This week includes anything already overdue.", Modifier.fillMaxWidth()) {
            if (ins.forecast.isEmpty()) Empty("Nothing scheduled in the next four weeks")
            else {
                val max = (ins.forecast.maxOf { r -> r.weeks.max() }).coerceAtLeast(1)
                HeaderRow(listOf("Owner" to 2.2f) + ins.forecastWeeks.map { it to 1f } + listOf("No date" to 1f))
                ins.forecast.forEach { r ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(r.name, Modifier.weight(2.2f), style = MaterialTheme.typography.labelLarge, color = KarColors.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        r.weeks.forEach { c -> Heat(c, max, Modifier.weight(1f)) }
                        Text(if (r.noDate > 0) "${r.noDate}" else "–", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = KarColors.Slate, textAlign = TextAlign.Center)
                    }
                }
            }
        }

        // ---------------------------------------------------------- data health
        Card("Data health", "Things to tidy so reports and reminders stay reliable", Modifier.fillMaxWidth()) {
            ins.health.forEach { h ->
                Row(
                    Modifier.fillMaxWidth().clickable { onNavigate(if (h.label.startsWith("No owner")) Screen.Inbox else Screen.Overdue) }.padding(vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(8.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(if (h.count == 0) KarColors.Green else KarColors.Amber))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(h.label, style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
                        Text(h.hint, style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                    }
                    Text("${h.count}", style = MaterialTheme.typography.titleMedium, color = if (h.count == 0) KarColors.Green else KarColors.Navy, fontWeight = FontWeight.SemiBold)
                }
                HorizontalDivider(color = KarColors.Border)
            }
        }
    }
}

@Composable
private fun Card(title: String, subtitle: String, modifier: Modifier, content: @Composable () -> Unit) {
    DepthCard(modifier = modifier, elevation = 3.dp) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = KarColors.Navy)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun Empty(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = KarColors.Slate, modifier = Modifier.padding(vertical = 8.dp))

@Composable
private fun HeaderRow(cols: List<Pair<String, Float>>) {
    Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        cols.forEachIndexed { i, (label, w) ->
            Text(label, Modifier.weight(w), style = MaterialTheme.typography.labelSmall, color = KarColors.Slate, textAlign = if (i == 0) TextAlign.Start else TextAlign.Center)
        }
    }
    HorizontalDivider(color = KarColors.Border)
}

@Composable
@Composable
private fun androidx.compose.foundation.layout.RowScope.Cell(text: String, weight: Float, color: Color = KarColors.Ink, bold: Boolean = false) {
    Text(text, Modifier.weight(weight), style = MaterialTheme.typography.labelLarge, color = color, textAlign = TextAlign.Center, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal)
}

@Composable
private fun Heat(count: Int, max: Int, modifier: Modifier) {
    val frac = count.toFloat() / max
    val bg = if (count == 0) Color.Transparent else KarColors.SkyMid.copy(alpha = 0.15f + 0.6f * frac)
    Box(modifier.padding(horizontal = 3.dp).height(28.dp).clip(RoundedCornerShape(6.dp)).background(bg), contentAlignment = Alignment.Center) {
        Text(if (count == 0) "–" else "$count", style = MaterialTheme.typography.labelLarge, color = if (count == 0) KarColors.Slate else KarColors.Ink, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun BucketBars(buckets: List<Bucket>, tone: Color) {
    val max = (buckets.maxOfOrNull { it.count } ?: 1).coerceAtLeast(1)
    buckets.forEach { b ->
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(b.label, Modifier.width(96.dp), style = MaterialTheme.typography.labelMedium, color = KarColors.Slate)
            Row(Modifier.weight(1f).height(14.dp)) {
                Box(
                    Modifier.fillMaxWidth(if (b.count == 0) 0.01f else b.count.toFloat() / max).fillMaxHeight()
                        .clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp))
                        .background(if (b.danger) tone else KarColors.SkyMid),
                )
            }
            Text("${b.count}", Modifier.padding(start = 8.dp).width(36.dp), style = MaterialTheme.typography.labelLarge, color = KarColors.Ink, fontWeight = FontWeight.SemiBold)
        }
    }
}
