package de.fgna.pocketdev.nightshift

import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import de.fgna.pocketdev.checks.Quiet
import de.fgna.pocketdev.copyText
import de.fgna.pocketdev.diagnostics.DiagnosticDraftBuilder
import de.fgna.pocketdev.project.ProjectCommandBuilder.shellQuote
import de.fgna.pocketdev.project.RepositoryEndpoint
import de.fgna.pocketdev.ui.PocketDevPage
import de.fgna.pocketdev.ui.SuggestedButton
import org.json.JSONObject

/** A task as text for a chat or an agent outside Nightshift, for example when a limit is reached (#258). */
internal object TaskContext {
    private const val ISSUE = "POCKETDEV_ISSUE:"
    private const val REVISION = "POCKETDEV_REVISION:"

    /** Reads the issue with the sign-in of the GitHub tool on the server. */
    fun script(item: BoardItem): String {
        require(RepositoryEndpoint.validName(item.repository)) { "${item.repository} is no GitHub repository." }
        val path = "repos/${item.repository}"
        return """
            command -v gh >/dev/null 2>&1 || { echo 'The GitHub command line tool gh is missing on this server.' >&2; exit 3; }
            issue="@(gh api ${shellQuote("$path/issues/${item.number}")} -q '{title,body} | tojson' </dev/null)" || exit 4
            revision="@(gh api ${shellQuote("$path/commits/HEAD")} -q .sha </dev/null)" || exit 4
            printf '$ISSUE%s\n$REVISION%s\n' "@issue" "@revision"
        """.trimIndent().replace("@", "$")
    }

    /** Secrets that are recognizable are removed. The owner still reads the text before it is copied. */
    fun text(item: BoardItem, output: String): String {
        fun line(start: String) = output.lines().firstOrNull { it.startsWith(start) }?.removePrefix(start)?.trim()
        val issue = line(ISSUE)?.let { runCatching { JSONObject(it) }.getOrNull() }
        checkNotNull(issue) { "The answer of GitHub was not understood." }
        val body = if (issue.isNull("body")) "" else issue.optString("body").trim()
        return DiagnosticDraftBuilder.redact(listOfNotNull(
            "# ${issue.optString("title")}",
            "Repository: ${item.repository}\n${item.kind} #${item.number}: ${item.url}" +
                line(REVISION)?.takeIf { it.isNotEmpty() }?.let { "\nRevision: $it" }.orEmpty() +
                item.pullUrl.takeIf { it.isNotEmpty() }?.let { "\nPull request: $it" }.orEmpty(),
            body.ifEmpty { "The issue has no description." },
            item.note.takeIf { it.isNotBlank() }?.let { "## State so far\n\n$it" },
            "## How to work\n\nFollow AGENTS.md or CLAUDE.md of the repository if you can read it. Ask for files that you need and do not guess what they contain.",
            "## At the end\n\nWrite a short comment for the issue: what was changed or decided, which tests ran with which result, and what is still open.",
        ).joinToString("\n\n"))
    }

    /** A rough size, because every model counts differently. */
    fun size(text: String): String = "About ${((text.length / 4 + 50) / 100).coerceAtLeast(1) * 100} tokens"
}

/** Nothing is copied before the owner has seen it. */
@Composable
internal fun TaskPage(task: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable(task) { mutableStateOf(task) }
    PocketDevPage("Copy task", onClose) {
        Quiet("For a chat or an agent outside Nightshift. ${TaskContext.size(text)}. Remove what should not leave the server.")
        SuggestedButton(true, enabled = text.isNotBlank(), onClick = {
            copyText(context, text)
            Toast.makeText(context, "Task copied.", Toast.LENGTH_SHORT).show()
            onClose()
        }) { Text("Copy") }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Task") })
    }
}
