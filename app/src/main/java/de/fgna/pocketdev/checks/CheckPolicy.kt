package de.fgna.pocketdev.checks

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.security.MessageDigest

/** One command that a change can be checked with. */
data class Check(
    val id: String,
    val name: String,
    val command: String,
    /** Cannot be left out, unless the policy calls the whole change low-risk. */
    val required: Boolean = false,
    /** Part of the short selection. */
    val quick: Boolean = false,
    /** The check matters only if one of these files changed. Empty means always. */
    val paths: List<String> = emptyList(),
)

/** What a repository says about its checks. Read from the target branch, so that a change cannot loosen its own rules. */
data class CheckPolicy(
    val checks: List<Check>,
    /** Runs once in the fresh copy, for example to install dependencies. */
    val setup: String = "",
    /** A change of only these files needs no check. */
    val lowRisk: List<String> = emptyList(),
    /** A change of one of these files needs every check. */
    val risky: List<String> = emptyList(),
) {
    /** Changes with every rule, command and pattern. */
    val hash: String by lazy {
        val fields = listOf(setup) + lowRisk + "" + risky + "" + checks.flatMap { listOf(it.id, it.name, it.command, "${it.required} ${it.quick}") + it.paths + "" }
        MessageDigest.getInstance("SHA-256").digest(fields.joinToString("") { "${it.length}:$it" }.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val FILE = ".pocketdev/checks.json"
        private val ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")

        /** Throws if anything is not understood, because a misspelled rule would otherwise silently not apply. */
        fun parse(text: String): CheckPolicy {
            val root = runCatching { JsonParser.parseString(text).asJsonObject }.getOrElse { throw IllegalArgumentException("$FILE is not a valid JSON object.") }
            root.only("version", "setup", "checks", "lowRisk", "risky")
            require(root.get("version")?.let { runCatching { it.asInt }.getOrNull() } == 1) { "$FILE needs \"version\": 1." }
            val checks = (root.get("checks") as? JsonArray ?: throw IllegalArgumentException("$FILE has no list \"checks\".")).map { entry ->
                val check = entry as? JsonObject ?: throw IllegalArgumentException("$FILE: every check must be an object.")
                check.only("id", "name", "command", "required", "quick", "paths")
                val id = check.text("id")
                require(ID.matches(id)) { "$FILE: \"$id\" is not a valid check id." }
                val command = check.text("command").trim()
                require(command.isNotEmpty()) { "$FILE: the check $id has no command." }
                Check(id, check.text("name").ifBlank { id }, command, check.flag("required"), check.flag("quick"), check.patterns("paths"))
            }
            require(checks.isNotEmpty()) { "$FILE has no checks." }
            require(checks.distinctBy { it.id }.size == checks.size) { "$FILE uses a check id twice." }
            return CheckPolicy(checks, root.text("setup").trim(), root.patterns("lowRisk"), root.patterns("risky"))
        }

        private fun JsonObject.only(vararg known: String) {
            keySet().firstOrNull { it !in known }?.let { throw IllegalArgumentException("$FILE: \"$it\" is unknown.") }
        }

        private fun JsonElement?.string(name: String): String {
            if (this == null) return ""
            require(isJsonPrimitive && asJsonPrimitive.isString) { "$FILE: \"$name\" must be text." }
            return asString
        }

        private fun JsonObject.text(name: String) = get(name).string(name)

        private fun JsonObject.flag(name: String): Boolean {
            val value = get(name) ?: return false
            require(value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) { "$FILE: \"$name\" must be true or false." }
            return value.asBoolean
        }

        private fun JsonObject.patterns(name: String): List<String> {
            val value = get(name) ?: return emptyList()
            require(value is JsonArray) { "$FILE: \"$name\" must be a list." }
            return value.map { it.string(name).also { pattern -> require(pattern.isNotBlank()) { "$FILE: \"$name\" has an empty entry." } } }
        }
    }
}

/** Patterns as in .gitattributes: * stays within a folder, ** crosses folders, and a pattern without / fits any folder. */
internal object PathPatterns {
    /** Git quotes names with special characters. They cannot be compared, so callers must assume the worst. */
    fun readable(path: String) = !path.startsWith("\"")

    fun matches(pattern: String, path: String): Boolean {
        val full = if ('/' in pattern) pattern.removePrefix("/") else "**/$pattern"
        return regex(if (full.endsWith("/")) "$full**" else full).matches(path)
    }

    private fun regex(pattern: String): Regex {
        val result = StringBuilder()
        var index = 0
        while (index < pattern.length) {
            when {
                pattern.startsWith("**/", index) -> { result.append("(?:.*/)?"); index += 3 }
                pattern.startsWith("**", index) -> { result.append(".*"); index += 2 }
                pattern[index] == '*' -> { result.append("[^/]*"); index++ }
                pattern[index] == '?' -> { result.append("[^/]"); index++ }
                else -> { result.append(Regex.escape(pattern[index].toString())); index++ }
            }
        }
        return Regex(result.toString(), RegexOption.DOT_MATCHES_ALL)
    }
}

enum class CheckLevel(val label: String) { SKIP("Skip"), QUICK("Quick"), TARGETED("Targeted"), FULL("Full") }

/** Which checks a change needs. Decided from its files and the policy before anything runs. */
class CheckAssessment(
    val policy: CheckPolicy,
    /** The changed files, or null if there are too many to look at. */
    files: List<String>?,
    /** Checks that failed on exactly this revision. They have to pass before anything else counts. */
    failed: Set<String> = emptySet(),
) {
    val required: Set<String>
    val recommended: CheckLevel
    val reason: String
    private val targeted: Set<String>

    init {
        val all = policy.checks.map { it.id }.toSet()
        val unreadable = files?.any { !PathPatterns.readable(it) } ?: true
        fun touched(patterns: List<String>) = files.orEmpty().firstOrNull { file -> patterns.any { PathPatterns.matches(it, file) } }
        val rulesChanged = files?.contains(CheckPolicy.FILE) ?: false
        val risky = touched(policy.risky)
        val everything = when {
            files == null -> "too many files changed"
            files.isEmpty() -> "no changed files were found"
            unreadable -> "a file name has special characters"
            rulesChanged -> "the rules for checks changed"
            risky != null -> "$risky is marked as risky"
            else -> null
        }
        val lowRisk = everything == null && files!!.all { file -> policy.lowRisk.any { PathPatterns.matches(it, file) } }
        when {
            everything != null -> {
                required = all
                targeted = all
                recommended = CheckLevel.FULL
                reason = "Every check is needed, because $everything."
            }
            lowRisk -> {
                required = failed intersect all
                targeted = required
                recommended = if (required.isEmpty()) CheckLevel.SKIP else CheckLevel.TARGETED
                reason = if (required.isEmpty()) "Only low-risk files changed." else "Only low-risk files changed, but a check failed on this revision."
            }
            else -> {
                val matching = policy.checks.filter { it.paths.isEmpty() || touched(it.paths) != null }
                required = matching.filter { it.required }.map { it.id }.toSet() + (failed intersect all)
                targeted = matching.map { it.id }.toSet() + required
                recommended = if (targeted == all) CheckLevel.FULL else if (targeted == quick()) CheckLevel.QUICK else CheckLevel.TARGETED
                val left = policy.checks.filter { it.id !in targeted }.joinToString { it.name }
                reason = if (left.isEmpty()) "The changed files concern every check." else "The changed files do not concern: $left."
            }
        }
    }

    private fun quick() = required + policy.checks.filter { it.quick }.map { it.id }

    fun selection(level: CheckLevel): Set<String> = when (level) {
        CheckLevel.SKIP -> emptySet()
        CheckLevel.QUICK -> quick()
        CheckLevel.TARGETED -> targeted
        CheckLevel.FULL -> policy.checks.map { it.id }.toSet()
    }

    /** Null if the owner may choose exactly these checks. */
    fun refusal(selected: Set<String>): String? {
        val missing = policy.checks.filter { it.id in required && it.id !in selected }
        return if (missing.isEmpty()) null else "Required: ${missing.joinToString { it.name }}"
    }

    fun levelOf(selected: Set<String>): CheckLevel? =
        (listOf(recommended) + CheckLevel.entries).firstOrNull { selection(it) == selected }

    /** Whether the owner leaves out something that is recommended. */
    fun belowRecommendation(selected: Set<String>) = !selected.containsAll(selection(recommended))
}
