package com.kargroup.planner.ui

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kargroup.planner.data.TaskEntity
import com.kargroup.planner.desktop.DesktopApp
import com.kargroup.planner.desktop.FieldDef
import com.kargroup.planner.desktop.Rule
import com.kargroup.planner.desktop.RuleChange
import com.kargroup.planner.desktop.RuleContext
import com.kargroup.planner.desktop.RuleKinds
import com.kargroup.planner.desktop.RulesEngine
import com.kargroup.planner.desktop.WfDef
import com.kargroup.planner.desktop.WfRun
import com.kargroup.planner.desktop.WorkflowEngine
import com.kargroup.planner.desktop.describe
import com.kargroup.planner.ui.components.DepthCard
import com.kargroup.planner.ui.components.OutlinedTextField
import com.kargroup.planner.ui.components.Text
import com.kargroup.planner.ui.theme.KarColors
import com.kargroup.planner.util.Ist
import kotlinx.coroutines.launch

/** Rules, custom fields, workflows and the background jobs, on one page with four tabs. */
@Composable
fun AutomationScreen(app: DesktopApp, tasks: List<TaskEntity>, onSaveCsv: (String, String) -> Unit, onToast: (String) -> Unit) {
    var tab by remember { mutableStateOf(0) }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Automation", style = MaterialTheme.typography.headlineSmall, color = KarColors.Navy)
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf("Rules", "Custom fields", "Workflows", "Background & Outlook").forEachIndexed { i, l ->
                Pill(l, tab == i) { tab = i }; Spacer(Modifier.width(8.dp))
            }
        }
        when (tab) {
            0 -> RulesTab(app, tasks, onToast)
            1 -> FieldsTab(app, tasks, onSaveCsv)
            2 -> WorkflowsTab(app, onToast)
            else -> BackgroundTab(app, onToast)
        }
    }
}

// ------------------------------------------------------------------ rules

@Composable
private fun RulesTab(app: DesktopApp, tasks: List<TaskEntity>, onToast: (String) -> Unit) {
    val rules by app.rules.rules.collectAsState()
    val log by app.rules.log.collectAsState()
    val tagMap by app.tags.assigned.collectAsState()
    val fieldValues by app.fields.values.collectAsState()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<Rule?>(null) }
    var preview by remember { mutableStateOf<List<RuleChange>?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "When an open activity matches a condition, do something to it. Rules switched to Automatic also run by themselves every minute while the app is open; the others run when you press Preview & run.",
            style = MaterialTheme.typography.bodySmall, color = KarColors.Slate, modifier = Modifier.weight(1f),
        )
        OutlinedButton(onClick = { editing = Rule(name = "", condition = "OVERDUE_DAYS", conditionValue = "3", action = "SET_PRIORITY", actionValue = "very_high") }) { Text("Add rule") }
        Spacer(Modifier.width(8.dp))
        Button(onClick = {
            val snap = app.database.snapshot()
            preview = RulesEngine.preview(rules, snap.tasks, Ist.today(), RuleContext(tagMap, snap.projects, app.fields.byName()))
        }, enabled = rules.any { it.enabled }) { Text("Preview & run") }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        if (rules.isEmpty()) item { Text("No rules yet. Press Add rule.", color = KarColors.Slate) }
        items(rules) { r ->
            DepthCard(Modifier.fillMaxWidth(), elevation = 2.dp) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = r.enabled, onCheckedChange = { app.rules.upsert(r.copy(enabled = it)) })
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.name.ifBlank { "Rule" } + if (r.auto) "  ·  AUTOMATIC" else "", style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
                        Text("When an open activity ${RuleKinds.conditionLabel(r.condition)} ${r.conditionValue} → ${RuleKinds.actionLabel(r.action)} ${r.actionValue}", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                    }
                    TextButton(onClick = { editing = r }) { Text("Edit") }
                    TextButton(onClick = { app.rules.remove(r.id) }) { Text("Delete") }
                }
            }
        }
        if (log.isNotEmpty()) {
            item { Text("What the rules did recently", style = MaterialTheme.typography.labelLarge, color = KarColors.Navy, modifier = Modifier.padding(top = 8.dp)) }
            items(log.take(15)) { Text(it, style = MaterialTheme.typography.labelSmall, color = KarColors.Slate) }
        }
    }
    editing?.let { r -> RuleDialog(r, onDismiss = { editing = null }) { app.rules.upsert(it); editing = null } }
    preview?.let { changes ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(if (changes.isEmpty()) "Nothing to change" else "${changes.size} change${if (changes.size == 1) "" else "s"} will be made") },
            text = {
                Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (changes.isEmpty()) Text("No open activity matches your rules right now.", color = KarColors.Slate)
                    changes.take(12).forEach { c -> Text("• ${c.before.text.take(70)}  (${c.rule.name.ifBlank { "rule" }}: ${c.describe()})", style = MaterialTheme.typography.bodySmall, color = KarColors.Ink) }
                    if (changes.size > 12) Text("+ ${changes.size - 12} more", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                }
            },
            confirmButton = {
                TextButton(onClick = { val c = changes; preview = null; scope.launch { val n = app.jobs.applyChanges(c); onToast("$n activit${if (n == 1) "y" else "ies"} updated") } }, enabled = changes.isNotEmpty()) { Text("Apply") }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun <T> Picker(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) { Text(options.firstOrNull { it.first == selected }?.second ?: "Choose…") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (k, l) -> DropdownMenuItem(text = { Text(l) }, onClick = { onSelect(k); open = false }) }
        }
    }
}

@Composable
private fun RuleDialog(rule: Rule, onDismiss: () -> Unit, onSave: (Rule) -> Unit) {
    var r by remember { mutableStateOf(rule) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rule") },
        text = {
            Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(r.name, { r = r.copy(name = it) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("When an open activity …", style = MaterialTheme.typography.labelLarge, color = KarColors.Navy)
                Picker(RuleKinds.conditions, r.condition, { r = r.copy(condition = it) })
                if (r.condition in RuleKinds.needsConditionValue)
                    OutlinedTextField(r.conditionValue, { r = r.copy(conditionValue = it) }, label = { Text("Value") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("… then", style = MaterialTheme.typography.labelLarge, color = KarColors.Navy)
                Picker(RuleKinds.actions, r.action, { r = r.copy(action = it) })
                OutlinedTextField(r.actionValue, { r = r.copy(actionValue = it) }, label = { Text("Value") }, singleLine = true, keepCase = r.action == "SEND_EMAIL" || r.action == "ADD_NOTE", modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = r.auto, onCheckedChange = { r = r.copy(auto = it) })
                    Spacer(Modifier.width(10.dp))
                    Text("Run automatically every minute", style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
                }
                Text("E-mails are only prepared for you to review in Outlook E-mails; nothing is sent by a rule.", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(r) }, enabled = r.name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ------------------------------------------------------------------ custom fields

private val fieldTypes = listOf("TEXT" to "Text", "NUMBER" to "Number", "DATE" to "Date (yyyy-mm-dd)", "CHOICE" to "Choice list")

@Composable
private fun FieldsTab(app: DesktopApp, tasks: List<TaskEntity>, onSaveCsv: (String, String) -> Unit) {
    val defs by app.fields.defs.collectAsState()
    val values by app.fields.values.collectAsState()
    var editing by remember { mutableStateOf<FieldDef?>(null) }
    var query by remember { mutableStateOf("") }
    val open = remember(tasks, query) { tasks.filter { !it.done && (query.isBlank() || it.text.contains(query.trim(), true)) }.sortedBy { it.dueDate ?: "9999" }.take(200) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Add your own columns to activities (for example Client, Amount, Invoice no.). Fill them in below, use them in rules (\"custom field equals\") and export them to Excel.",
            style = MaterialTheme.typography.bodySmall, color = KarColors.Slate, modifier = Modifier.weight(1f),
        )
        OutlinedButton(onClick = { editing = FieldDef(name = "") }) { Text("Add field") }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = { onSaveCsv("KAR-Planner-activities-with-fields-${Ist.todayStr()}.csv", app.fields.csv(tasks)) }, enabled = defs.isNotEmpty()) { Text("Export for Excel") }
    }
    defs.forEach { d ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${d.name}  ·  ${fieldTypes.firstOrNull { it.first == d.type }?.second}" + if (d.type == "CHOICE") "  (${d.options.joinToString(", ")})" else "", style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink, modifier = Modifier.weight(1f))
            TextButton(onClick = { editing = d }) { Text("Edit") }
            TextButton(onClick = { app.fields.remove(d.id) }) { Text("Delete") }
        }
    }
    if (defs.isEmpty()) Text("No custom fields yet.", color = KarColors.Slate)
    else {
        OutlinedTextField(query, { query = it }, label = { Text("Find an activity") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
            items(open) { t ->
                DepthCard(Modifier.fillMaxWidth(), elevation = 1.dp) {
                    Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1.4f)) {
                            Text(t.text, style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
                            Text(listOfNotNull(t.assignee, t.dueDate?.let { "due ${Ist.friendly(it)}" }).joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                        }
                        defs.forEach { d ->
                            val v = values[t.id]?.get(d.id).orEmpty()
                            if (d.type == "CHOICE") Picker(listOf("" to "—") + d.options.map { it to it }, v, { app.fields.set(t.id, d.id, it) }, Modifier.width(150.dp))
                            else OutlinedTextField(
                                v, { x -> app.fields.set(t.id, d.id, if (d.type == "NUMBER") x.filter { c -> c.isDigit() || c in ".,-" } else x) },
                                label = { Text(d.name) }, singleLine = true, keepCase = true, modifier = Modifier.width(150.dp),
                            )
                        }
                    }
                }
            }
        }
    }
    editing?.let { d ->
        var f by remember(d.id) { mutableStateOf(d) }
        var opts by remember(d.id) { mutableStateOf(d.options.joinToString(", ")) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Custom field") },
            text = {
                Column(Modifier.width(440.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(f.name, { f = f.copy(name = it) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Picker(fieldTypes, f.type, { f = f.copy(type = it) })
                    if (f.type == "CHOICE") OutlinedTextField(opts, { opts = it }, label = { Text("Choices, separated by commas") }, singleLine = true, keepCase = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton(enabled = f.name.isNotBlank(), onClick = {
                    app.fields.upsert(f.copy(name = f.name.trim(), options = if (f.type == "CHOICE") opts.split(',').map { it.trim() }.filter { it.isNotEmpty() } else emptyList())); editing = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
}

// ------------------------------------------------------------------ workflows

@Composable
private fun WorkflowsTab(app: DesktopApp, onToast: (String) -> Unit) {
    val defs by app.workflows.defs.collectAsState()
    val runs by app.workflows.runs.collectAsState()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<WfDef?>(null) }
    var starting by remember { mutableStateOf<WfDef?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "A workflow is a chain of stages, each with an owner and a number of days. Starting one creates an activity for stage 1; when that activity is completed, the next stage's activity appears for its owner (checked every minute).",
            style = MaterialTheme.typography.bodySmall, color = KarColors.Slate, modifier = Modifier.weight(1f),
        )
        OutlinedButton(onClick = { editing = WfDef(name = "", stages = emptyList()) }) { Text("New workflow") }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
        items(defs) { d ->
            DepthCard(Modifier.fillMaxWidth(), elevation = 2.dp) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.name, style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink, fontWeight = FontWeight.Medium)
                        Text(d.stages.joinToString("  →  ") { it.name + if (it.owner.isNotBlank()) " (${it.owner})" else "" }, style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                    }
                    Button(onClick = { starting = d }, enabled = d.stages.isNotEmpty()) { Text("Start") }
                    TextButton(onClick = { editing = d }) { Text("Edit") }
                    TextButton(onClick = { app.workflows.removeDef(d.id) }) { Text("Delete") }
                }
            }
        }
        if (runs.isNotEmpty()) item { Text("Running and finished workflows", style = MaterialTheme.typography.labelLarge, color = KarColors.Navy, modifier = Modifier.padding(top = 8.dp)) }
        items(runs.sortedBy { if (it.status == "ACTIVE") 0 else 1 }) { r ->
            DepthCard(Modifier.fillMaxWidth(), elevation = 1.dp) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${r.defName}: ${r.title}", style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink, fontWeight = FontWeight.Medium)
                            Text(
                                when (r.status) {
                                    "ACTIVE" -> "Stage ${r.stageIndex + 1} of ${r.stageNames.size}: ${r.stageNames.getOrElse(r.stageIndex) { "" }}"
                                    "DONE" -> "Finished"
                                    else -> "Stopped"
                                },
                                style = MaterialTheme.typography.labelMedium, color = if (r.status == "ACTIVE") KarColors.SkyDeep else KarColors.Slate,
                            )
                        }
                        if (r.status == "ACTIVE" && r.stageIndex > 0) TextButton(onClick = { scope.launch { app.jobs.sendBack(r); onToast("Sent back one stage") } }) { Text("Send back") }
                        TextButton(onClick = { app.workflows.removeRun(r.id) }) { Text(if (r.status == "ACTIVE") "Stop & remove" else "Remove") }
                    }
                    r.log.takeLast(4).forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = KarColors.Slate) }
                }
            }
        }
    }
    editing?.let { d ->
        var name by remember(d.id) { mutableStateOf(d.name) }
        var stages by remember(d.id) { mutableStateOf(WorkflowEngine.stagesText(d.stages)) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Workflow") },
            text = {
                Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Text("One stage per line:  Stage name | Owner | Days to finish", style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
                    OutlinedTextField(stages, { stages = it }, label = { Text("Stages") }, modifier = Modifier.fillMaxWidth().height(170.dp))
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank() && WorkflowEngine.parseStages(stages).isNotEmpty(), onClick = {
                    app.workflows.upsertDef(d.copy(name = name.trim(), stages = WorkflowEngine.parseStages(stages))); editing = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
        )
    }
    starting?.let { d ->
        var title by remember(d.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { starting = null },
            title = { Text("Start \"${d.name}\"") },
            text = { OutlinedTextField(title, { title = it }, label = { Text("What is this for? (e.g. Airtel Nov invoice)") }, singleLine = true, modifier = Modifier.width(460.dp)) },
            confirmButton = {
                TextButton(enabled = title.isNotBlank(), onClick = { val t = title.trim(); starting = null; scope.launch { app.jobs.startWorkflow(d, t); onToast("Workflow started – stage 1 activity created") } }) { Text("Start") }
            },
            dismissButton = { TextButton(onClick = { starting = null }) { Text("Cancel") } },
        )
    }
}

// ------------------------------------------------------------------ background jobs / Outlook

@Composable
private fun BackgroundTab(app: DesktopApp, onToast: (String) -> Unit) {
    val j = app.jobs
    val scope = rememberCoroutineScope()
    val note by j.writeNote.collectAsState()
    var calAuto by remember { mutableStateOf(j.calendarAuto) }
    var minutes by remember { mutableStateOf(j.calendarMinutes.toString()) }
    var flagT by remember { mutableStateOf(j.flagTasks) }
    var clear by remember { mutableStateOf(j.clearFlags) }
    var due by remember { mutableStateOf(j.dueSync) }
    var watch by remember { mutableStateOf(j.watchTranscripts) }
    var folder by remember { mutableStateOf(j.transcriptFolder) }
    var alert by remember { mutableStateOf(j.timerAlertMinutes.toString()) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("These run by themselves while KAR Planner is open (also minimised to the tray). Outlook features need the classic Outlook app, already open and signed in.", style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
        Section("Outlook calendar → Minutes of Meeting")
        Toggle("Add each meeting from my Outlook calendar to Minutes of Meeting when it starts (title, date, start time and participants)", calAuto) { calAuto = it; j.calendarAuto = it }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Read the calendar every", style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit); minutes.toIntOrNull()?.let { m -> j.calendarMinutes = m } }, singleLine = true, modifier = Modifier.width(80.dp))
            Spacer(Modifier.width(8.dp))
            Text("minutes (2–240)", style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
        }
        Section("Flagged e-mails")
        Toggle("Make an activity (\"Follow up: subject\", with the flag due date) for every flagged e-mail in Outlook, from all mailboxes, each only once. Read every few minutes while Outlook is open", flagT) { flagT = it; j.flagTasks = it }
        Section("Write back to Outlook")
        Toggle("When an activity made from a flagged e-mail is marked completed, mark that e-mail's flag as complete in Outlook (within about a minute)", clear) { clear = it; j.clearFlags = it }
        Toggle("Show my planner due dates on my Outlook calendar (all-day items \"Due: …\", category KAR Planner, next 90 days)", due) { due = it; j.dueSync = it }
        Row {
            OutlinedButton(onClick = { scope.launch { onToast(j.removeDueItems()) } }) { Text("Remove those items from Outlook") }
        }
        if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.labelMedium, color = KarColors.SkyDeep)
        Section("Teams transcripts")
        Toggle("Pick up a Teams transcript (.vtt) as soon as it is saved in this folder and make draft minutes from it", watch) { watch = it; j.watchTranscripts = it }
        OutlinedTextField(folder, { folder = it; j.transcriptFolder = it }, label = { Text("Folder") }, singleLine = true, keepCase = true, modifier = Modifier.fillMaxWidth())
        Text("Teams does not hand recordings to Outlook, so download the transcript from the meeting in Teams (it lands in Downloads). The minutes use the Outlook meeting that ended just before, if found. Only files saved after you switched this on are used.", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
        Section("Time tracking")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Remind me when a timer has been running for", style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(alert, { alert = it.filter(Char::isDigit); alert.toIntOrNull()?.let { m -> j.timerAlertMinutes = m } }, singleLine = true, modifier = Modifier.width(90.dp))
            Spacer(Modifier.width(8.dp))
            Text("minutes", style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
        }
        Section("Run now")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { scope.launch { j.runRulesAndWorkflows(); onToast("Rules and workflows checked") } }) { Text("Run rules & workflows") }
            OutlinedButton(onClick = { scope.launch { j.refreshCalendar(manual = true); onToast("Outlook read again") } }) { Text("Read Outlook now") }
        }
    }
}

@Composable
private fun Section(t: String) { Text(t, style = MaterialTheme.typography.titleSmall, color = KarColors.Navy, modifier = Modifier.padding(top = 8.dp)) }

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(checked = value, onCheckedChange = onChange)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink, modifier = Modifier.weight(1f))
    }
}
