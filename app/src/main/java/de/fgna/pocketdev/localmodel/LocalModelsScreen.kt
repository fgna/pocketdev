package de.fgna.pocketdev.localmodel

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import de.fgna.pocketdev.ui.PocketDevNavigationMenu
import java.util.Locale

@Composable
fun LocalModelsScreen(onNavigate: (String) -> Unit, terminalEnabled: Boolean, vm: LocalModelViewModel = viewModel()) {
    val state by vm.state.collectAsState()
    var removing by remember { mutableStateOf<LocalModelProfile?>(null) }
    // Model files have no registered type, so the picker cannot filter them.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::chooseFile) }
    fun pick() = picker.launch(arrayOf("*/*"))
    val idle = state.activity == ModelActivity.IDLE
    LaunchedEffect(Unit) { vm.checkFiles() }
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Local models", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = ::pick, enabled = idle) { Text("Add model") }
                PocketDevNavigationMenu(onNavigate = onNavigate, terminalEnabled = terminalEnabled)
            }
        }
        if (idle) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant) else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Run on this phone, without a server or internet. They only answer questions and have no access to your projects. For tools like Claude Code on a server, use Agents.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.collection.models.isEmpty()) {
                Text("Download a model in GGUF format with your browser, then tap Add model. Files of 0.5 to 2 GB suit most phones.")
            }
            state.collection.models.forEach { model ->
                ModelRow(model, model.id == state.collection.selected?.id, state.unavailable[model.id], idle, { vm.select(model.id) }, { vm.edit(model.id) }) { removing = model }
            }
            if (state.collection.models.isNotEmpty()) {
                OutlinedTextField(state.question, vm::setQuestion, Modifier.fillMaxWidth(), label = { Text("Question") }, maxLines = 8)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (idle) Button(onClick = vm::ask, enabled = state.question.isNotBlank()) { Text("Ask ${state.collection.selected?.name.orEmpty()}") }
                    else Button(onClick = vm::stop, enabled = state.activity != ModelActivity.STOPPING) { Text("Stop") }
                    Text(
                        when (state.activity) {
                            ModelActivity.IDLE -> ""
                            ModelActivity.LOADING -> "Loading the model…"
                            ModelActivity.ANSWERING -> "Answering…"
                            ModelActivity.STOPPING -> "Stopping…"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.answer.isNotEmpty()) {
                Text(state.answeredBy, style = MaterialTheme.typography.titleSmall)
                SelectionContainer { Text(state.answer.trim()) }
            }
        }
    }
    state.editing?.let { model ->
        AlertDialog(
            onDismissRequest = vm::closeEditor,
            title = { Text(if (model.id.isEmpty()) "New local model" else "Edit local model") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(model.name, vm::rename, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                    Text("${model.fileName} · ${size(model.sizeBytes)}", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = ::pick) { Text("Choose another file") }
                    state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = vm::saveEditor, enabled = model.name.isNotBlank()) { Text("Save model") } },
            dismissButton = { TextButton(onClick = vm::closeEditor) { Text("Cancel") } },
        )
    }
    removing?.let { model ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${model.name}?") },
            text = { Text("Only the entry in PocketDev is removed. The file ${model.fileName} stays on the phone.") },
            confirmButton = { TextButton(onClick = { removing = null; vm.remove(model.id) }) { Text("Remove model") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ModelRow(
    model: LocalModelProfile, selected: Boolean, problem: String?, enabled: Boolean,
    onSelect: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().selectable(selected, enabled, Role.RadioButton, onClick = onSelect),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            RadioButton(selected, onClick = null, enabled = enabled, modifier = Modifier.padding(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(model.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    listOf(model.fileName, size(model.sizeBytes), model.description, "llama.cpp").filter(String::isNotBlank).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    problem ?: "Available", style = MaterialTheme.typography.bodySmall,
                    color = if (problem == null) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                )
            }
        }
        Row {
            TextButton(onClick = onEdit, enabled = enabled) { Text("Edit") }
            TextButton(onClick = onRemove, enabled = enabled) { Text("Remove") }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

private fun size(bytes: Long): String =
    if (bytes >= 1_000_000_000) String.format(Locale.US, "%.1f GB", bytes / 1e9) else "${bytes / 1_000_000} MB"
