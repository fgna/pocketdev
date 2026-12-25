package de.fgna.pocketdev

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import de.fgna.pocketdev.workflow.ApkStage
import de.fgna.pocketdev.workflow.ApkWorkflow
import de.fgna.pocketdev.workflow.StageState
import de.fgna.pocketdev.workflow.StageStatus

/** One line per stage. Tapping a stage shows the end of its output. */
@Composable
internal fun ApkWorkflowView(workflow: ApkWorkflow) {
    var opened by remember { mutableStateOf<Pair<ApkStage, String>?>(null) }
    Column(modifier = Modifier.fillMaxWidth()) {
        workflow.stages.forEach { state ->
            val key = state.stage to state.test
            StageLine(state.label, state.status, state.statusText(), state.note, state.output, opened == key) {
                opened = key.takeIf { it != opened }
            }
        }
    }
}

@Composable
internal fun StageLine(label: String, status: StageStatus, statusText: String, note: String, output: String, open: Boolean, onToggle: () -> Unit) {
    val hasOutput = output.isNotBlank()
    Column(modifier = Modifier.fillMaxWidth().clickable(enabled = hasOutput, onClick = onToggle).padding(vertical = 6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.size(18.dp), contentAlignment = Alignment.Center) { StageSymbol(status) }
            Text(
                "$label — $statusText",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = when (status) {
                    StageStatus.FAILED -> MaterialTheme.colorScheme.error
                    StageStatus.PENDING, StageStatus.SKIPPED, StageStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurface
                },
            )
            if (hasOutput) Text(
                if (open) "Hide" else "Output",
                style = MaterialTheme.typography.bodySmall,
                color = if (status == StageStatus.FAILED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (note.isNotBlank() && note != statusText) Text(
            note,
            modifier = Modifier.padding(start = 26.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (hasOutput && open) SelectionContainer {
        Text(
            output.takeLast(OUTPUT_TAIL),
            modifier = Modifier.fillMaxWidth().padding(start = 26.dp, bottom = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
}

private const val OUTPUT_TAIL = 4_000

@Composable
internal fun StageSymbol(status: StageStatus) = when (status) {
    StageStatus.RUNNING -> CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
    StageStatus.PASSED, StageStatus.REUSED -> Text("✓", color = MaterialTheme.colorScheme.onSurfaceVariant)
    StageStatus.FAILED -> Text("✕", color = MaterialTheme.colorScheme.error)
    StageStatus.CANCELLED -> Text("■", color = MaterialTheme.colorScheme.onSurfaceVariant)
    StageStatus.PENDING, StageStatus.SKIPPED -> Text("○", color = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal fun StageState.statusText(): String = when (status) {
    StageStatus.PENDING -> "Pending"
    StageStatus.RUNNING -> "In progress"
    StageStatus.PASSED -> if (stage == ApkStage.RETRIEVE) "APK ready" else "Passed"
    StageStatus.REUSED -> if (stage == ApkStage.TEST) "Already passed" else "Cached"
    StageStatus.SKIPPED -> "Skipped"
    StageStatus.FAILED -> "Failed"
    StageStatus.CANCELLED -> "Stopped"
}
