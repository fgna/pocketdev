package de.fgna.pocketdev

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.workflow.TestOption

/** The tests of a project while the owner chooses among them. */
data class TestChoice(val projectId: String, val options: List<TestOption>? = null, val problem: String? = null)

/** What runs before the build, in a few words. */
internal fun testSummary(selected: Map<String, String>, android: Boolean): String {
    val names = when (selected.size) {
        0 -> "none"
        in 1..3 -> selected.values.joinToString()
        else -> "${selected.size} selected"
    }
    return if (android) "Tests before the build: $names" else "Tests: $names"
}

@Composable
internal fun TestChoiceDialog(choice: TestChoice, selected: Map<String, String>, canRun: Boolean, onToggle: (TestOption) -> Unit, onRun: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Tests") },
    text = {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            choice.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            when {
                choice.options == null && choice.problem == null -> Text("Looking for tests…")
                choice.options?.isEmpty() == true -> Text("No tests were found. Enter a Test command under Projects → Edit, or add rules to the repository.")
            }
            choice.options?.forEach { option ->
                Row(
                    modifier = Modifier.fillMaxWidth().toggleable(option.id in selected, role = Role.Checkbox) { onToggle(option) },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(option.id in selected, onCheckedChange = null)
                    Column {
                        Text(option.name)
                        Text(option.command, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    },
    confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    dismissButton = { if (choice.options?.any { it.id in selected } == true) TextButton(onClick = onRun, enabled = canRun) { Text("Run now") } },
)
