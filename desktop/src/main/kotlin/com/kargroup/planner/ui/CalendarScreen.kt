package com.kargroup.planner.ui

import com.kargroup.planner.data.ui
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import com.kargroup.planner.desktop.CalEvent
import com.kargroup.planner.desktop.CalendarLogic
import com.kargroup.planner.desktop.FlaggedMail
import com.kargroup.planner.desktop.OutlookCalendar
import com.kargroup.planner.desktop.OutlookSnapshot
import com.kargroup.planner.ui.components.DepthCard
import com.kargroup.planner.ui.components.OutlinedTextField
import com.kargroup.planner.ui.components.Text
import com.kargroup.planner.ui.theme.KarColors
import com.kargroup.planner.util.Ist
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

private val hm = DateTimeFormatter.ofPattern("HH:mm")

/** Your Outlook calendar and flagged e-mails next to your activities. Read from the Outlook app on this PC. */
@Composable
fun CalendarScreen(
    snap: OutlookSnapshot?,
    loading: Boolean,
    lastSync: Long,
    onRefresh: () -> Unit,
    tasks: List<TaskEntity>,
    onCreateMom: (CalEvent) -> Unit,
    onCreateAllMoms: (List<CalEvent>) -> Unit,
    onCreateTask: (String, String?) -> Unit,
    onCreateMailTasks: (List<FlaggedMail>) -> Unit,
    onToast: (String) -> Unit,
) {
    var days by remember { mutableStateOf(14) }
    var tab by remember { mutableStateOf(0) }
    var inviteOpen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (snap == null || System.currentTimeMillis() - lastSync > 120_000) onRefresh() }
    val s = snap
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Outlook calendar & mail", style = MaterialTheme.typography.headlineSmall, color = KarColors.Navy)
                Text("Meetings from your Outlook, activities due each day and free time." + (if (lastSync > 0) "  Last read ${java.time.LocalTime.ofInstant(java.time.Instant.ofEpochMilli(lastSync), java.time.ZoneId.systemDefault()).format(hm)}; read again automatically while Outlook is open." else ""), style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
            }
            OutlinedButton(onClick = { snap?.let { onCreateAllMoms(it.events.filter { e -> e.start.toLocalDate() <= Ist.today() }) } }, enabled = snap?.events?.isNotEmpty() == true) { Text("Add today's & past meetings to MoM") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = { inviteOpen = true }) { Text("New meeting invite") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onRefresh) { Text("Refresh now") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill("Calendar", tab == 0) { tab = 0 }
            Spacer(Modifier.width(8.dp))
            Pill("Flagged e-mails${s?.flagged?.size?.let { " ($it)" } ?: ""}", tab == 1) { tab = 1 }
            Spacer(Modifier.width(16.dp))
            listOf(7, 14, 30).forEach { d -> Pill("$d days", days == d) { days = d }; Spacer(Modifier.width(6.dp)) }
        }
        when {
            s == null -> if (loading) Text("Reading your Outlook…", color = KarColors.Slate)
            s.error != null -> DepthCard(Modifier.fillMaxWidth(), elevation = 2.dp) {
                Column(Modifier.padding(16.dp)) {
                    Text("Outlook is not available", style = MaterialTheme.typography.titleSmall, color = KarColors.Red)
                    Text(s.error, style = MaterialTheme.typography.bodySmall, color = KarColors.Ink)
                    Text("This page needs Windows with the classic Outlook app installed and signed in. Close any open Outlook dialog and press Refresh.", style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
                }
            }
            tab == 0 -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (s.diag.isNotBlank()) Text(s.diag, style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                CalendarList(s, tasks, days, onCreateMom, onCreateTask)
            }
            else -> MailList(s.flagged, onCreateMailTasks)
        }
    }
    if (inviteOpen) InviteDialog(onDismiss = { inviteOpen = false }) { subject, start, mins, who, body ->
        inviteOpen = false
        val err = withInvite(subject, start, mins, who, body)
        onToast(err ?: "Invite opened in Outlook – review it and press Send")
    }
}

private fun withInvite(subject: String, start: LocalDateTime, mins: Int, who: List<String>, body: String) =
    OutlookCalendar.createInvite(subject, start, mins, who, body)

@Composable
private fun CalendarList(s: OutlookSnapshot, tasks: List<TaskEntity>, days: Int, onCreateMom: (CalEvent) -> Unit, onCreateTask: (String, String?) -> Unit) {
    val today = Ist.today()
    val dayList = (0 until days).map { today.plusDays(it.toLong()) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxSize()) {
        items(dayList) { day ->
            val evs = s.events.filter { it.start.toLocalDate() <= day && it.end.toLocalDate() >= day && !(it.end.toLocalDate() == day && it.end.toLocalTime() == LocalTime.MIN && it.start.toLocalDate() < day) }
            val due = tasks.filter { !it.done && it.dueDate == day.toString() }
            if (day.dayOfWeek.value >= 6 && evs.isEmpty() && due.isEmpty()) return@items
            val free = CalendarLogic.freeSlots(s.events, day)
            DepthCard(Modifier.fillMaxWidth(), elevation = 2.dp) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(Ist.friendly(day.toString()) + "  ·  " + Ist.formatFull(day.toString()), style = MaterialTheme.typography.titleSmall, color = KarColors.Navy)
                    evs.forEach { e ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (e.allDay) "All day" else "${e.start.format(hm)}–${e.end.format(hm)}", style = MaterialTheme.typography.labelLarge, color = KarColors.SkyDeep, modifier = Modifier.width(110.dp))
                            Column(Modifier.weight(1f)) {
                                Text(e.subject, style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink, fontWeight = FontWeight.Medium)
                                val sub = listOf(e.location, e.attendees.take(4).joinToString(", ") + if (e.attendees.size > 4) " +${e.attendees.size - 4}" else "").filter { it.isNotBlank() }.joinToString(" · ")
                                if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                            }
                            if (!e.allDay && e.start.toLocalDate() == day) {
                                TextButton(onClick = { onCreateMom(e) }) { Text("Create MoM") }
                                TextButton(onClick = { onCreateTask("Prepare for ${e.subject}".ui(), day.toString()) }) { Text("Prep task") }
                            }
                        }
                    }
                    if (evs.isEmpty()) Text("No meetings", style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
                    if (due.isNotEmpty()) {
                        Text("Activities due (${due.size})", style = MaterialTheme.typography.labelLarge, color = KarColors.Navy)
                        due.take(6).forEach { Text("• ${it.text}" + (it.assignee?.let { a -> " · $a" } ?: ""), style = MaterialTheme.typography.bodySmall, color = KarColors.Ink) }
                        if (due.size > 6) Text("+ ${due.size - 6} more", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                    }
                    if (day.dayOfWeek.value < 6) Text(
                        if (free.isEmpty()) "No free slot of 30 min or more between 09:00 and 18:00"
                        else "Free: " + free.joinToString("  ·  ") { "${it.first.format(hm)}–${it.second.format(hm)}" },
                        style = MaterialTheme.typography.labelMedium, color = if (free.isEmpty()) KarColors.Red else KarColors.Slate,
                    )
                }
            }
        }
    }
}

@Composable
private fun MailList(mail: List<FlaggedMail>, onCreateTasks: (List<FlaggedMail>) -> Unit) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        if (mail.isNotEmpty()) item { Button(onClick = { onCreateTasks(mail) }) { Text("Create action plan: ${mail.size} activit${if (mail.size == 1) "y" else "ies"} from flagged e-mails") } }
        if (mail.isEmpty()) item { Text("No flagged e-mails in your Inbox. Flag an e-mail in Outlook to see it here.", color = KarColors.Slate) }
        items(mail) { m ->
            DepthCard(Modifier.fillMaxWidth(), elevation = 2.dp) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.subject, style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink, fontWeight = FontWeight.Medium)
                        Text("${m.from} · ${m.received.replace('T', ' ').take(16)}" + (if (m.due.isNotBlank()) " · flag due ${m.due}" else ""), style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                        if (m.preview.isNotBlank()) Text(m.preview.replace('\n', ' ').take(180), style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
                    }
                    TextButton(onClick = { onCreateTasks(listOf(m)) }) { Text("Create activity") }
                }
            }
        }
    }
}

@Composable
private fun InviteDialog(onDismiss: () -> Unit, onOpen: (String, LocalDateTime, Int, List<String>, String) -> Unit) {
    var subject by remember { mutableStateOf("") }
    var date by remember { mutableStateOf(Ist.today().plusDays(1).toString()) }
    var time by remember { mutableStateOf("10:00") }
    var mins by remember { mutableStateOf("30") }
    var who by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    val start = runCatching { LocalDateTime.of(LocalDate.parse(date.trim()), LocalTime.parse(time.trim().padStart(5, '0'))) }.getOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New meeting invite") },
        text = {
            Column(Modifier.width(480.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Opens in Outlook so you can check it and press Send yourself.", style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
                OutlinedTextField(subject, { subject = it }, label = { Text("Subject") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(date, { date = it }, label = { Text("Date (yyyy-mm-dd)") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(time, { time = it }, label = { Text("Time") }, singleLine = true, modifier = Modifier.width(90.dp))
                    OutlinedTextField(mins, { mins = it }, label = { Text("Minutes") }, singleLine = true, modifier = Modifier.width(90.dp))
                }
                OutlinedTextField(who, { who = it }, label = { Text("To (e-mail addresses, separated by ;)") }, singleLine = true, keepCase = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(body, { body = it }, label = { Text("Agenda / message") }, keepCase = true, modifier = Modifier.fillMaxWidth().padding(top = 2.dp), minLines = 3)
            }
        },
        confirmButton = {
            TextButton(
                enabled = subject.isNotBlank() && start != null,
                onClick = { onOpen(subject.trim(), start!!, mins.trim().toIntOrNull() ?: 30, who.split(';', ',').map { it.trim() }.filter { it.isNotEmpty() }, body) },
            ) { Text("Open in Outlook") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun Pill(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = if (selected) KarColors.SkyDeep else KarColors.Card,
        border = if (selected) null else BorderStroke(1.dp, KarColors.Border),
    ) {
        Text(label, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge, color = if (selected) androidx.compose.ui.graphics.Color.White else KarColors.Ink)
    }
}
