package dev.daniel.minihub.apps.traditions

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.daniel.minihub.core.ArmedButton
import dev.daniel.minihub.core.ChoiceRow
import dev.daniel.minihub.core.MiniTopBar

// ── Filter: button below the kind filter, dialog with one checkbox per group ──

/** "📂 All groups" or "📂 Family, Work" (the visible groups besides the default one). */
@Composable
internal fun GroupFilterButton(repo: TraditionsRepo, onClick: () -> Unit) {
    val label = if (repo.hiddenGroups.isEmpty()) "All groups"
    else {
        val shown = repo.sortedGroups().filter { it.id != repo.defaultGroup && it.id !in repo.hiddenGroups }
        if (shown.isEmpty()) "Only ${repo.group(repo.defaultGroup)?.name ?: "default"}"
        else shown.joinToString(", ") { it.name }
    }
    TextButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text("📂 $label ▾", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun GroupFilterDialog(repo: TraditionsRepo, onManage: () -> Unit, onDismiss: () -> Unit) {
    val others = repo.sortedGroups().filter { it.id != repo.defaultGroup }
    // Visible non-default groups, edited locally until "Show".
    var visible by remember { mutableStateOf(others.map { it.id }.filter { it !in repo.hiddenGroups }.toSet()) }
    val allOn = others.all { it.id in visible }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Show memories of") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (others.isNotEmpty()) {
                    CheckRow("All groups", null, checked = allOn, enabled = true) {
                        visible = if (allOn) emptySet() else others.map { it.id }.toSet()
                    }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                }
                repo.group(repo.defaultGroup)?.let { d ->
                    CheckRow(d.name, "Default · always shown", checked = true, enabled = false) {}
                }
                for (g in others) key(g.id) {
                    CheckRow(g.name, null, checked = g.id in visible, enabled = true) {
                        visible = if (g.id in visible) visible - g.id else visible + g.id
                    }
                }
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = onManage) { Text("Manage groups…") }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                repo.showOnlyGroups(visible)
                onDismiss()
            }) { Text("Show") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun CheckRow(title: String, subtitle: String?, checked: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ── Entry form: which group a memory belongs to ─────────────────────

@Composable
internal fun GroupPicker(repo: TraditionsRepo, selected: String, onSelect: (String) -> Unit) {
    var newName by rememberSaveable { mutableStateOf("") }
    val add = {
        if (newName.isNotBlank()) {
            onSelect(repo.addGroup(newName))
            newName = ""
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Label("Group")
        for (row in repo.sortedGroups().chunked(3)) {
            ChoiceRow(row.map { it.id }, selected, { id -> repo.group(id)?.name ?: "" }, onSelect)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                label = { Text("New group") },
                placeholder = { Text("Kindergarten") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { add() }),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = add, enabled = newName.isNotBlank()) { Text("+", fontSize = 24.sp) }
        }
    }
}

// ── Manage: add, rename, choose the default, delete ─────────────────

@Composable
internal fun GroupsScreen(repo: TraditionsRepo, nav: Nav) {
    var newName by rememberSaveable { mutableStateOf("") }
    // Id of the group being renamed, and the edited name.
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var renameText by rememberSaveable { mutableStateOf("") }
    val add = {
        if (newName.isNotBlank()) {
            repo.addGroup(newName)
            newName = ""
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        MiniTopBar("Memory groups", nav.pop)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Memories of the default group are always shown. Deleting a group moves its memories to the default group. Tap a name to rename it.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
            for (g in repo.sortedGroups()) key(g.id) {
                val isDefault = g.id == repo.defaultGroup
                if (renaming == g.id) {
                    val save = {
                        repo.renameGroup(g.id, renameText)
                        renaming = null
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = renameText,
                            onValueChange = { renameText = it },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { save() }),
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = save, enabled = renameText.isNotBlank()) { Text("✓") }
                        TextButton(onClick = { renaming = null }) { Text("✕") }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(
                            Modifier.weight(1f).clickable {
                                renaming = g.id
                                renameText = g.name
                            }.padding(vertical = 8.dp, horizontal = 4.dp),
                        ) {
                            Text(
                                g.name,
                                fontSize = 16.sp,
                                fontWeight = if (isDefault) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val n = repo.memoryCount(g.id)
                            Text(
                                (if (isDefault) "Default · " else "") + if (n == 1) "1 memory" else "$n memories",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (!isDefault) {
                            TextButton(onClick = { repo.makeDefaultGroup(g.id) }) { Text("Make default") }
                            ArmedButton("Delete", onConfirm = { repo.deleteGroup(g.id) })
                        }
                    }
                }
                HorizontalDivider()
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("New group") },
                    placeholder = { Text("Family, Kindergarten, Work, Holidays…") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { add() }),
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = add, enabled = newName.isNotBlank()) { Text("+", fontSize = 24.sp) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
