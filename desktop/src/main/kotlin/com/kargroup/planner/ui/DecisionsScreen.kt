package com.kargroup.planner.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kargroup.planner.data.MeetingMinuteEntity
import com.kargroup.planner.desktop.InsightsCalc
import com.kargroup.planner.ui.components.DepthCard
import com.kargroup.planner.ui.components.OutlinedTextField
import com.kargroup.planner.ui.components.Text
import com.kargroup.planner.ui.theme.KarColors
import com.kargroup.planner.util.Ist

private data class DecisionRow(val meeting: MeetingMinuteEntity, val text: String)

/** Every key decision and every open action from all Minutes of Meeting, searchable in one place. */
@Composable
fun DecisionsScreen(
    meetings: List<MeetingMinuteEntity>,
    onOpenMeeting: (MeetingMinuteEntity) -> Unit,
) {
    var tab by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    val decisions = remember(meetings) {
        meetings.sortedByDescending { it.meetingDate }.flatMap { m -> m.keyDecisions.filter { it.isNotBlank() }.map { DecisionRow(m, it) } }
    }
    val actions = remember(meetings) { InsightsCalc.openActions(meetings) }
    val q = query.trim()
    fun hit(vararg s: String) = q.isEmpty() || q.split(" ").filter { it.isNotBlank() }.all { w -> s.any { it.contains(w, ignoreCase = true) } }
    val shownDecisions = decisions.filter { hit(it.text, it.meeting.title) }
    val shownActions = actions.filter { hit(it.text, it.assignee, it.meeting.title) }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Decisions & actions", style = MaterialTheme.typography.headlineSmall, color = KarColors.Navy)
        Text("Everything decided or still open across all meetings. Click a row to open its minutes.", style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Tab("Decisions (${decisions.size})", tab == 0) { tab = 0 }
            Spacer(Modifier.width(8.dp))
            Tab("Open actions (${actions.size})", tab == 1) { tab = 1 }
            Spacer(Modifier.width(16.dp))
            OutlinedTextField(query, { query = it }, label = { Text("Search") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
            if (tab == 0) {
                if (shownDecisions.isEmpty()) item { Text(if (decisions.isEmpty()) "No decisions recorded yet" else "Nothing matches your search", color = KarColors.Slate) }
                items(shownDecisions) { d ->
                    DepthCard(Modifier.fillMaxWidth(), elevation = 2.dp, onClick = { onOpenMeeting(d.meeting) }) {
                        Column(Modifier.padding(14.dp)) {
                            Text(d.text, style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
                            Text("${d.meeting.title} · ${Ist.formatFull(d.meeting.meetingDate)}", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                        }
                    }
                }
            } else {
                if (shownActions.isEmpty()) item { Text(if (actions.isEmpty()) "No open actions – well done" else "Nothing matches your search", color = KarColors.Slate) }
                items(shownActions) { a ->
                    DepthCard(Modifier.fillMaxWidth(), elevation = 2.dp, onClick = { onOpenMeeting(a.meeting) }) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(a.text, style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
                                Text("${a.assignee} · ${a.meeting.title} · ${Ist.formatFull(a.meeting.meetingDate)}", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(horizontalAlignment = Alignment.End) {
                                if (a.overdueDays > 0) Text("${a.overdueDays}d overdue", style = MaterialTheme.typography.labelMedium, color = KarColors.Red, fontWeight = FontWeight.SemiBold)
                                else Text(a.dueDate?.let { "Due ${Ist.friendly(it)}" } ?: "No date", style = MaterialTheme.typography.labelMedium, color = KarColors.Slate)
                                Text("open ${a.ageDays}d", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Tab(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = if (selected) KarColors.SkyDeep else KarColors.Card,
        border = if (selected) null else BorderStroke(1.dp, KarColors.Border),
    ) {
        Text(label, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge, color = if (selected) androidx.compose.ui.graphics.Color.White else KarColors.Ink)
    }
}
