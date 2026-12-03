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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kargroup.planner.data.TaskEntity
import com.kargroup.planner.desktop.Rule
import com.kargroup.planner.desktop.RuleChange
import com.kargroup.planner.desktop.RuleKinds
import com.kargroup.planner.desktop.RulesEngine
import com.kargroup.planner.ui.components.DepthCard
import com.kargroup.planner.ui.components.OutlinedTextField
import com.kargroup.planner.ui.components.Text
import com.kargroup.planner.ui.theme.KarColors
import com.kargroup.planner.util.Ist

/** Simple "when … then …" rules for open activities. Always shows what would change before anything is changed. */
@Composable
fun AutomationScreen(
    rules: List<Rule>,
    tasks: List<TaskEntity>,
    onSaveRule: (Rule) -> Unit,
    onDeleteRule: (String) -> Unit,
    onApply: (List<RuleChange>) -> Unit,
) {
    var editing by remember { mutableStateOf<Rule?>(null) }
    var preview by remember { mutableStateOf<List<RuleChange>?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Automation rules", style = MaterialTheme.typography.headlineSmall, color = KarColors.Navy)
                Text("Example: when an activity is overdue by 3 days, set its priority to very_high. Rules run only when you press Run, after you see the preview.", style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
            }
            OutlinedButton(onClick = { editing = Rule(name = "", condition = "OVERDUE_DAYS", conditionValue = "3", action = "SET_PRIORITY", actionValue = "very_high") }) { Text("Add rule") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = { preview = RulesEngine.preview(rules, tasks, Ist.today()) }, enabled = rules.any { it.enabled }) { Text("Preview & run") }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
            if (rules.isEmpty()) item { Text("No rules yet. Press Add rule.", color = KarColors.Slate) }
            items(rules) { r ->
                DepthCard(Modifier.fillMaxWidth(), elevation = 2.dp) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Switch(checked = r.enabled, onCheckedChange = { onSaveRule(r.copy(enabled = it)) })
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.name.ifBlank { "Rule" }, style = MaterialTheme.typography.bodyMedium, color = KarColors.Ink)
                            Text("When an open activity ${RuleKinds.conditionLabel(r.condition)} ${r.conditionValue} → ${RuleKinds.actionLabel(r.action)} ${r.actionValue}", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                        }
                        TextButton(onClick = { editing = r }) { Text("Edit") }
                        TextButton(onClick = { onDeleteRule(r.id) }) { Text("Delete") }
                    }
                }
            }
        }
    }
    editing?.let { r -> RuleDialog(r, onDismiss = { editing = null }) { onSaveRule(it); editing = null } }
    preview?.let { changes ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(if (changes.isEmpty()) "Nothing to change" else "${changes.size} change${if (changes.size == 1) "" else "s"} will be made") },
            text = {
                Column(Modifier.width(560.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (changes.isEmpty()) Text("No open activity matches your rules right now.", color = KarColors.Slate)
                    changes.take(12).forEach { c ->
                        Text("• ${c.after.text.take(70)}  (${c.rule.name.ifBlank { "rule" }}: " + describe(c) + ")", style = MaterialTheme.typography.bodySmall, color = KarColors.Ink)
                    }
                    if (changes.size > 12) Text("+ ${changes.size - 12} more", style = MaterialTheme.typography.labelSmall, color = KarColors.Slate)
                }
            },
            confirmButton = { TextButton(onClick = { onApply(changes); preview = null }, enabled = changes.isNotEmpty()) { Text("Apply") } },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("Cancel") } },
        )
    }
}

private fun describe(c: RuleChange): String = buildList {
    if (c.before.priority != c.after.priority) add("priority ${c.before.priority ?: "none"} → ${c.after.priority}")
    if (c.before.dueDate != c.after.dueDate) add("due ${c.before.dueDate ?: "none"} → ${c.after.dueDate}")
    if (c.before.assignee != c.after.assignee) add("owner ${c.before.assignee ?: "none"} → ${c.after.assignee}")
}.joinToString(", ")

@Composable
private fun RuleDialog(rule: Rule, onDismiss: () -> Unit, onSave: (Rule) -> Unit) {
    var r by remember { mutableStateOf(rule) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rule") },
        text = {
            Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(r.name, { r = r.copy(name = it) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("When an open activity …", style = MaterialTheme.typography.labelLarge, color = KarColors.Navy)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RuleKinds.conditions.forEach { (k, l) -> Pill(l.substringBefore(" N").take(26), r.condition == k) { r = r.copy(condition = k) } }
                }
                Text(RuleKinds.conditionLabel(r.condition), style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
                if (r.condition == "OVERDUE_DAYS" || r.condition == "TEXT_CONTAINS")
                    OutlinedTextField(r.conditionValue, { r = r.copy(conditionValue = it) }, label = { Text(if (r.condition == "OVERDUE_DAYS") "Days" else "Word") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("… then", style = MaterialTheme.typography.labelLarge, color = KarColors.Navy)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RuleKinds.actions.forEach { (k, l) -> Pill(l.substringBefore(" (").substringBefore(" to").take(22), r.action == k) { r = r.copy(action = k) } }
                }
                Text(RuleKinds.actionLabel(r.action), style = MaterialTheme.typography.bodySmall, color = KarColors.Slate)
                OutlinedTextField(r.actionValue, { r = r.copy(actionValue = it) }, label = { Text("Value") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = { onSave(r) }, enabled = r.name.isNotBlank()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
