package com.kargroup.planner.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kargroup.planner.data.QuickItem
import com.kargroup.planner.data.QuickParse
import com.kargroup.planner.ui.components.OutlinedTextField
import com.kargroup.planner.ui.components.Text
import com.kargroup.planner.ui.theme.KarColors
import com.kargroup.planner.util.Ist

/** Paste several lines (from Word, Excel or an e-mail) and turn each line into an activity. */
@Composable
fun PasteListDialog(onDismiss: () -> Unit, onCreate: (List<QuickItem>) -> Unit) {
    var text by remember { mutableStateOf("") }
    val items = remember(text) { QuickParse.parseList(text, Ist.today()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste a list as activities") },
        text = {
            Column(Modifier.width(560.dp)) {
                Text(
                    "One activity per line. Add @Owner, a date at the end (by Friday, tomorrow, 16 Dec, end of next week) and !high, !vh or !med.",
                    style = MaterialTheme.typography.bodySmall, color = KarColors.Slate,
                )
                OutlinedTextField(
                    text, { text = it },
                    label = { Text("Lines") },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(160.dp),
                )
                if (items.isNotEmpty()) {
                    Text("Preview – ${items.size} activit${if (items.size == 1) "y" else "ies"}", style = MaterialTheme.typography.labelLarge, color = KarColors.Navy, modifier = Modifier.padding(top = 10.dp))
                    Column(Modifier.heightIn(max = 170.dp).verticalScroll(rememberScrollState())) {
                        items.forEach { i ->
                            Text(
                                i.text + listOfNotNull(i.assignee?.let { "  ·  $it" }, i.dueDate?.let { "  ·  ${Ist.friendly(it)}" }, i.priority?.let { "  ·  ${it.replace('_', ' ')}" }).joinToString(""),
                                style = MaterialTheme.typography.bodySmall, color = KarColors.Ink, modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onCreate(items) }, enabled = items.isNotEmpty()) { Text("Create ${items.size}") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
