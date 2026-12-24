package de.fgna.pocketdev.acceptance

import com.google.gson.JsonParser
import de.fgna.pocketdev.diagnostics.DiagnosticDraftBuilder
import de.fgna.pocketdev.diagnostics.DiagnosticIssueDraft

/** One open check in an acceptance issue. [section] and [line] are exactly as in the issue, to find it again. */
data class AcceptanceItem(
    val issue: Int,
    val section: String,
    val line: String,
    val title: String,
    val text: String,
    /** What was proven before, from the same section. */
    val evidence: String = "",
) {
    val key get() = "$issue\n$section\n$line"
    val sectionTitle get() = AcceptanceIssue.plain(section.trimStart('#'))

    /** The id of the automated check that covers this, if the issue names one. */
    val coveredBy get() = Regex("""(?i)\bcovered by check\s+`?([A-Za-z0-9._-]+)`?""").find(line)?.groupValues?.get(1)?.trimEnd('.')

    /** Pull requests and issues that this check belongs to. */
    val references get() = Regex("""#(\d+)""").findAll("$section\n$line\n$evidence").map { it.groupValues[1].toInt() }.toSet()
}

/** An issue with open checks. Its title starts with "Acceptance:" or with a tag such as "[MVP Acceptance]". */
data class AcceptanceIssue(val number: Int, val title: String, val items: List<AcceptanceItem>) {
    companion object {
        private val name = Regex("""(?i)^\s*(acceptance\s*:|\[[^\]]*\bacceptance\b[^\]]*])""")
        private val task = Regex("""^[-*] \[ ] (.+)$""")

        fun parse(json: String): List<AcceptanceIssue> = JsonParser.parseString(json).asJsonArray.map { it.asJsonObject }
            .filter { name.containsMatchIn(it.get("title").asString) }
            .map { issue ->
                val number = issue.get("number").asInt
                AcceptanceIssue(number, issue.get("title").asString, items(number, issue.get("body")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()))
            }
            .filter { it.items.isNotEmpty() }.sortedByDescending { it.number }

        fun items(issue: Int, body: String): List<AcceptanceItem> {
            val lines = body.lines().map { it.removeSuffix("\r") }
            val evidence = mutableMapOf<String, String>()
            val found = mutableListOf<AcceptanceItem>()
            var section = ""
            for ((index, line) in lines.withIndex()) {
                if (line.startsWith("#") && line.trimStart('#').startsWith(" ")) section = line
                if (Regex("""(?i)^\*\*[^*]*evidence""").containsMatchIn(line)) evidence[section] = plain(line)
                val text = task.find(line)?.groupValues?.get(1) ?: continue
                val rest = lines.drop(index + 1).takeWhile { it.startsWith("  ") && it.isNotBlank() }
                val bold = Regex("""^\*\*(.+?)\*\*(.*)$""").find(text)
                found += AcceptanceItem(
                    issue, section, line,
                    title = plain(bold?.groupValues?.get(1) ?: "").trimEnd(':'),
                    text = (listOf(bold?.groupValues?.get(2) ?: text) + rest).joinToString("\n") { plain(it) }.trim(),
                )
            }
            return found.map { it.copy(evidence = evidence[it.section].orEmpty()) }
        }

        /** Markdown without the marks that only get in the way on a phone. */
        fun plain(text: String) = text.replace(Regex("""\[([^\]]+)]\([^)]*\)"""), "$1").replace("**", "").replace("`", "").trim()
    }
}

enum class Verdict(val label: String) { PASSED("Passed"), FAILED("Failed"), SKIPPED("Skipped") }

data class Answer(val item: AcceptanceItem, val verdict: Verdict, val note: String = "", val seconds: Long = 0)

/** What the owner is testing. [commit] is null if nobody can tell which one it is. */
data class TestedVersion(val label: String, val commit: String?)

/** Answers that are not in an issue yet. They all belong to one version. */
data class AcceptanceSession(val id: String, val version: TestedVersion, val answers: List<Answer> = emptyList()) {
    fun of(item: AcceptanceItem) = answers.firstOrNull { it.item.key == item.key }
    fun with(answer: Answer) = copy(answers = answers.filterNot { it.item.key == answer.item.key } + answer)

    /** The comment for [issue], to be reviewed by the owner. */
    fun report(issue: Int): String {
        val own = answers.filter { it.item.issue == issue }
        val minutes = (own.sumOf { it.seconds } + 30) / 60
        return buildString {
            appendLine("## Owner checks: ${version.label}")
            appendLine()
            appendLine(Verdict.entries.joinToString(" · ") { verdict -> "${verdict.label}: ${own.count { it.verdict == verdict }}" } + " · Time by hand: $minutes min")
            appendLine()
            for (verdict in Verdict.entries) own.filter { it.verdict == verdict }.forEach { answer ->
                append("- ${verdict.label}: ${answer.item.shortName()}")
                if (answer.note.isNotBlank()) append(" — ${DiagnosticDraftBuilder.redact(answer.note.trim()).replace(Regex("\\s+"), " ")}")
                appendLine()
            }
            if (own.any { it.verdict != Verdict.PASSED }) {
                appendLine()
                appendLine("Failed and skipped checks stay open.")
            }
        }.trim()
    }

    /** A new issue for a failed check. Only what the register and the owner's note say, never logs or output. */
    fun defect(answer: Answer) = DiagnosticIssueDraft(
        title = "Owner check failed: ${answer.item.title.ifEmpty { answer.item.text.lineSequence().first() }.take(100)}",
        body = buildString {
            appendLine("Found while checking #${answer.item.issue} with: ${version.label}")
            appendLine()
            appendLine("## Check")
            appendLine()
            appendLine(answer.item.line.removeRange(0, 6))
            appendLine()
            appendLine("## What happened")
            appendLine()
            appendLine(DiagnosticDraftBuilder.redact(answer.note.trim()).ifEmpty { "(please describe)" })
        }.trim(),
    )

    private fun AcceptanceItem.shortName() =
        listOf(sectionTitle, title.ifEmpty { text.lineSequence().first().let { if (it.length > 100) it.take(100) + "…" else it } }).filter { it.isNotEmpty() }.joinToString(" › ")
}
