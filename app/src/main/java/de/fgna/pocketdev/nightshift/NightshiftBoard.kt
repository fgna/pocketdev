package de.fgna.pocketdev.nightshift

import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

enum class Column(val key: String, val label: String, val empty: String) {
    STOPPED("stopped", "Needs you", "Nothing needs you."),
    RUNNING("running", "Running", "Nothing is running."),
    QUEUED("queued", "Queued", "Nothing is queued. Queue items from Open."),
    OPEN("open", "Open", "Nothing open for an agent."),
    MERGED("merged", "Merged", "Nothing merged yet."),
}

/** A local presentation preference; never changes the queue or the server's order. */
enum class OpenSort(val label: String) {
    NEWEST("Newest first"),
    OLDEST("Oldest first"),
    UPDATED("Recently updated"),
    REPOSITORY("By repository");

    fun sort(items: List<BoardItem>): List<BoardItem> {
        // Unknown timestamps come last in every order. Issue numbers only break ties within a repository.
        val timestamps = compareBy<BoardItem, Instant?>(nullsLast(if (this == OLDEST) naturalOrder() else reverseOrder())) {
            if (this == UPDATED) it.updatedAt else it.createdAt
        }
        val order = if (this == REPOSITORY) compareBy<BoardItem> { it.repository }.then(timestamps) else timestamps
        return items.sortedWith(order.thenBy { it.repository }.thenBy { it.number })
    }
}

data class BoardItem(
    val repository: String,
    val number: Int,
    val title: String,
    val kind: String,
    val column: Column,
    val note: String,
    val url: String,
    val pullUrl: String,
    val labels: List<String>,
    val canQueue: Boolean,
    /** Tested and approved, but left for the owner to merge. */
    val ready: Boolean,
    val question: Boolean,
    val minutes: Int?,
    /** What wrote a finished item. Empty if that is not known. */
    val model: String = "",
    /** About how many percent of the weekly limit it took. */
    val used: Double? = null,
    /** What an open issue lacks before an agent should try it. Empty if it is ready, null if that is not known. */
    val gap: String? = null,
    /** Position in the whole queue, including repositories hidden by the filter. */
    val queuePosition: Int? = null,
    /** The current step of this issue, independent of other issues in the run. Null if the server does not tell it. */
    val step: String? = null,
    /** GitHub creation and update times, independently of the server's list order. */
    val createdAt: Instant? = null,
    val updatedAt: Instant? = null,
) {
    /** For the owner, such as an acceptance issue. The words come from the board. */
    val forOwner: Boolean get() = gap == "for you, not for an agent"

    val stepInWords: String? get() = when (step) {
        null -> null
        "writing" -> "Writing the change"
        "waiting" -> "Waiting to be tested"
        "testing" -> "Testing"
        "reviewing" -> "Being reviewed"
        "merging" -> "Merging"
        else -> "Preparing the change"
    }
}

/** What the items of a week or of a model came to. [corrections] and [used], in percent of the week, are for each item. */
data class Results(val title: String, val items: Int, val merged: Int, val corrections: Double, val used: Double?) {
    val inWords: String get() = listOfNotNull(
        "$merged of $items merged", String.format(Locale.ROOT, "%.1f corrections", corrections), used?.let { "about ${it.brief()} % of the week" },
    ).joinToString(" · ")
}

fun Double.brief(): String = String.format(Locale.ROOT, "%.1f", this).removeSuffix(".0")

/** One limit of a subscription. */
data class QuotaWindow(val name: String, val used: Float, val resetsAtMs: Long?, val setByOwner: Boolean = false)

/** When the week of a subscription is reset, set by the owner: [at] as HH:MM, always in the same time [zone]. */
data class WeeklyReset(val day: DayOfWeek, val at: String, val zone: String = ZoneId.systemDefault().id) {
    /** Names the time zone only if this phone is in another one now. */
    val inWords: String get() = "${day.getDisplayName(TextStyle.SHORT, Locale.getDefault())} $at" + if (zone == ZoneId.systemDefault().id) "" else ", $zone"
}

/** [maxUsd] is only set for an agent that is paid per use. */
data class Agent(val id: String, val windows: List<QuotaWindow>, val usd: Double, val maxUsd: Double?, val readAtMs: Long? = null, val reset: WeeklyReset? = null) {
    val label = when (id) { "claude" -> "Claude"; "codex" -> "Codex"; "local" -> "OpenCode (local)"; "openrouter" -> "OpenRouter"; else -> id }

    /** The limits that are used up. One that has been reset since the board was read counts no more. */
    fun usedUp(now: Long): List<QuotaWindow> = windows.filter { it.used > 99 && (it.resetsAtMs == null || it.resetsAtMs > now) }
}

/** Why a run would end at once: [agent] is chosen for a role, but has no capacity until [untilMs], if that is known. */
data class Shortage(val agent: Agent, val reviews: Boolean, val untilMs: Long?, val substitute: Substitute?)

/** Another agent for the role. [needsModel]: it would review its own work and has no model for that yet. */
data class Substitute(val agent: Agent, val needsModel: Boolean)

/** Empty means the default of the agent. With [review], it may also review its own work: a model or [SAME]. */
data class AgentModels(
    val agent: Agent, val model: String, val review: String,
    /** The model that writes for a label `effort: …`. */
    val byEffort: Map<String, String> = emptyMap(),
    /** The models the agent offers, by the name it understands. Empty if it does not tell. */
    val choices: List<Pair<String, String>> = emptyList(),
) {
    /** The effort whose model is used, which is the next higher one if [effort] has none. Null means [model]. */
    fun source(effort: String): String? = EFFORTS.dropWhile { it != effort }.firstOrNull { it in byEffort }

    companion object {
        /** Reviews with the model above, also if that is the default without a name. */
        const val SAME = "same"
        /** From the simplest task to the hardest. */
        val EFFORTS = listOf("instant", "medium", "high")
    }
}

/** Runs that start by themselves before capacity expires. [note] says when and why the next one does, with [atMs] in place of {at}. */
data class SpareStart(val on: Boolean, val note: String, val atMs: Long = 0, val prompt: String = "", val available: Boolean = true)

/** Legacy boards report individual steps. Newer boards report the open count in a dedicated acceptance issue. */
data class OwnerSteps(val repository: String, val number: Int, val pull: Int?, val steps: List<String>, val acceptanceCount: Int? = null) {
    val referenceNumber get() = pull ?: number
    val inWords get() = if (acceptanceCount != null) {
        "Left for you in ${repository.substringAfter('/')}: $acceptanceCount ${if (acceptanceCount == 1) "step" else "steps"}"
    } else "Left for you in ${repository.substringAfter('/')} #$referenceNumber" + when (steps.size) { 0 -> ""; 1 -> ": 1 step"; else -> ": ${steps.size} steps" }
    val url get() = if (pull != null) "https://github.com/$repository/pull/$pull" else "https://github.com/$repository/issues/$number"
}

/** What Nightshift's own board shows. */
data class NightshiftBoard(
    val items: List<BoardItem>,
    val repositories: List<String>,
    val problems: List<String>,
    val agents: List<Agent>,
    val implementer: String,
    val reviewer: String,
    /** The daily start as HH:MM, or empty. */
    val nightly: String,
    val active: Boolean,
    val status: String,
    val mergedToday: Int,
    val stoppedToday: Int,
    val log: String,
    val models: List<AgentModels> = emptyList(),
    val spare: SpareStart = SpareStart(false, "", available = false),
    /** The newest week comes first. */
    val weeks: List<Results> = emptyList(),
    val byModel: List<Results> = emptyList(),
    val byRepository: List<Results> = emptyList(),
    /** PocketDev brings its own version along and only knows that one. Empty for older ones. */
    val version: String = "",
    val ownerSteps: List<OwnerSteps> = emptyList(),
    val queueRevision: String = "",
    /** Empty for older versions, which cannot stop after the current PR either. */
    val runId: String = "",
    val stopAfterPr: Boolean = false,
    /** Idle with an empty queue and fresh, usable subscription capacity, as decided by the server. */
    val capacity: Boolean = false,
    /** Those of [repositories] whose finished items are left for the owner to merge. */
    val manual: List<String> = emptyList(),
) {
    /** Open issues that can be queued, each with what it lacks. */
    val candidates: List<BoardItem> = items.filter { it.column == Column.OPEN && it.canQueue && it.gap != null }

    val readyCount get() = candidates.count { it.gap.isNullOrEmpty() }
    val needsWork get() = spare.on && !active && spare.prompt.isNotEmpty()
    val queueAction get() = if (readyCount > 0) "Queue issues: $readyCount ready" else "Add or prepare issues"

    /** What the lists show: everything but open issues that are for the owner. */
    val listed: List<BoardItem> = items.filter { it.column != Column.OPEN || !it.forOwner }

    fun openIssues(repository: String? = null, sort: OpenSort = OpenSort.NEWEST): List<BoardItem> =
        sort.sort(listed.filter { it.column == Column.OPEN && (repository == null || it.repository == repository) })

    fun count(column: Column) = items.count { it.column == column }

    val running: List<BoardItem> get() = if (active) items.filter { it.column == Column.RUNNING } else emptyList()
    /** What the run does right now, such as the check that is being run or what it waits for. */
    val doing: String? get() = status.trim().ifEmpty { "Starting…".takeIf { running.isEmpty() } }.takeIf { active }
    val workingTitle: String get() = if (running.isEmpty()) "A run is active" else "Working on ${running.size} ${if (running.size == 1) "issue" else "issues"}"

    /** Only for a role with a chosen agent. For the others, Nightshift looks for a free one itself. */
    fun shortage(now: Long): Shortage? = listOf(true to reviewer, false to implementer).firstNotNullOfOrNull { (reviews, id) ->
        val agent = agents.firstOrNull { it.id == id } ?: return@firstNotNullOfOrNull null
        val limits = agent.usedUp(now).ifEmpty { return@firstNotNullOfOrNull null }
        val other = if (reviews) implementer else reviewer
        val substitutes = agents
            // An agent that costs money for each use is the owner's own decision.
            .filter { it.id != id && it.maxUsd == null && it.usedUp(now).isEmpty() }
            .map { free -> Substitute(free, needsModel = free.id == other && models.firstOrNull { it.agent.id == free.id }?.review.isNullOrEmpty()) }
        val until = limits.map { it.resetsAtMs }
        Shortage(agent, reviews, if (null in until) null else until.filterNotNull().max(), substitutes.minByOrNull { it.needsModel })
    }

    /** Names only the limits that are running out and have not reset since the board was read. */
    val scarceLimits: String? get() {
        val now = System.currentTimeMillis()
        val known = agents.flatMap { agent -> agent.windows.filter { it.resetsAtMs == null || it.resetsAtMs > now }.map { agent to 100 - it.used.coerceIn(0f, 100f) to it.name } }
        val low = known.filter { (limit, _) -> limit.second < LOW_PERCENT }
        return if (low.isEmpty()) null else "Limits: " + low.joinToString { (limit, name) -> "${limit.first.label}, $name ${limit.second.roundToInt()} %" } + " left"
    }

    val limitsInWords: String get() = scarceLimits ?: if (agents.all { it.windows.isEmpty() }) "Limits are not known yet" else "Limits: enough left"

    private val lastRun = log.substringAfterLast("Started nightshift.service").lines().map(String::trim)

    /** Why the last run ended although something is queued. Nightshift also keeps a reserve that the board does not show. */
    val whyEnded: String? = if (active) null else status.ifBlank { null } ?:
        lastRun.lastOrNull { line -> listOf("Not available now: ", "No capacity left for ").any(line::startsWith) }

    /** The agent whose login on the server failed in the last run. Older versions of Nightshift only repeat what Claude said. */
    val loggedOut: Agent? = if (active) null else agents.firstOrNull { agent ->
        lastRun.any { it.startsWith("${agent.id}: Login missing or expired") || it.startsWith("stopped: ${agent.id} failed: Failed to authenticate") }
    }

    companion object {
        private const val LOW_PERCENT = 20
        const val AUTOMATIC = "auto"

        fun parse(json: JSONObject, log: String): NightshiftBoard {
            val roles = json.optJSONObject("roles") ?: JSONObject()
            val run = json.optJSONObject("run") ?: JSONObject()
            val day = json.optJSONObject("day") ?: JSONObject()
            val quota = json.optJSONObject("quota") ?: JSONObject()
            return NightshiftBoard(
                items = json.getJSONArray("cards").objects().mapNotNull(::item),
                repositories = json.optJSONArray("repos").strings(),
                manual = json.optJSONArray("manual").strings(),
                problems = json.optJSONArray("errors").strings(),
                agents = quota.keys().asSequence().map { agent(it, quota.getJSONObject(it)) }.toList(),
                implementer = roles.optString("implementer", AUTOMATIC),
                reviewer = roles.optString("reviewer", AUTOMATIC),
                nightly = json.optString("nightly"),
                active = run.optBoolean("active"),
                runId = run.optString("id"),
                stopAfterPr = run.optBoolean("active") && run.optBoolean("stop_after_pr"),
                status = run.optString("status"),
                mergedToday = day.optInt("merged"),
                stoppedToday = day.optInt("stopped"),
                log = log,
                models = json.optJSONObject("models")?.let { models ->
                    models.keys().asSequence().map { id ->
                        val chosen = models.getJSONObject(id)
                        AgentModels(
                            Agent(id, emptyList(), 0.0, null), chosen.optString("model"), chosen.optString("review_model"),
                            chosen.optJSONObject("models")?.let { all -> all.keys().asSequence().associateWith(all::getString) }.orEmpty(),
                            chosen.optJSONArray("choices")?.objects()?.map { it.getString("id") to it.getString("name") }.orEmpty(),
                        )
                    }.toList()
                }.orEmpty(),
                weeks = json.optJSONObject("results")?.optJSONArray("weeks")?.objects()?.map { results(it, it.optString("week").substringAfter(' ').replaceFirstChar(Char::uppercase)) }?.reversed().orEmpty(),
                byModel = json.optJSONObject("results")?.optJSONArray("models")?.objects()?.map {
                    val model = it.optString("model").ifEmpty { Agent(it.optString("agent"), emptyList(), 0.0, null).label + ", default model" }
                    results(it, model + it.optString("effort").let { effort -> if (effort.isEmpty()) "" else ", effort: $effort" })
                }.orEmpty(),
                byRepository = json.optJSONObject("results")?.optJSONArray("repos")?.objects()?.map { results(it, it.optString("repo").substringAfter('/')) }.orEmpty(),
                version = json.optString("version"),
                queueRevision = json.optString("queue_revision"),
                ownerSteps = json.optJSONArray("steps").objects().map { row ->
                    val count = row.optInt("count", -1).takeIf { it >= 0 }
                    OwnerSteps(
                        row.getString("repo"), row.getInt("number"),
                        if (count == null) row.optInt("pull").takeIf { it > 0 } else null,
                        if (count == null) row.getJSONArray("steps").strings() else emptyList(),
                        count,
                    )
                },
                capacity = json.optBoolean("capacity"),
                spare = json.optJSONObject("spare")?.let { SpareStart(it.optBoolean("on"), it.optString("note"), (it.optDouble("at", 0.0) * 1000).toLong(), it.optString("prompt")) } ?: SpareStart(false, "", available = false),
            )
        }

        private fun results(value: JSONObject, title: String) =
            Results(title, value.optInt("items"), value.optInt("merged"), value.optDouble("corrections", 0.0), value.number("used"))

        private fun JSONObject.number(name: String): Double? = optDouble(name).takeUnless { it.isNaN() }

        private fun item(card: JSONObject): BoardItem? {
            val column = Column.entries.firstOrNull { it.key == card.optString("column") } ?: return null
            return BoardItem(
                repository = card.getString("repo"), number = card.getInt("number"), title = card.optString("title"),
                kind = card.optString("kind"), column = column, note = card.optString("note"),
                url = card.optString("url"), pullUrl = card.optString("pull_url"), labels = card.optJSONArray("labels").strings(),
                canQueue = card.optBoolean("can_queue"), ready = card.optBoolean("ready"), question = card.optBoolean("question"),
                minutes = card.number("minutes")?.let(Math::round)?.toInt(),
                model = card.optString("model"), used = card.number("used"),
                gap = if (card.isNull("gap")) null else card.optString("gap"),
                queuePosition = card.number("queue_position")?.toInt(),
                step = if (card.has("step")) card.getString("step") else null,
                createdAt = runCatching { Instant.parse(card.optString("created")) }.getOrNull(),
                updatedAt = runCatching { Instant.parse(card.optString("updated")) }.getOrNull(),
            )
        }

        private fun agent(id: String, value: JSONObject) = Agent(
            id = id,
            windows = value.optJSONArray("windows").objects().map { window ->
                QuotaWindow(
                    window.optString("name"), window.optDouble("used", 0.0).toFloat(),
                    window.optDouble("resets").takeUnless { it.isNaN() || it <= 0 }?.let { (it * 1000).toLong() },
                    window.optBoolean("set"),
                )
            },
            usd = value.optDouble("usd", 0.0),
            maxUsd = value.number("max_usd"),
            readAtMs = value.number("at")?.let { (it * 1000).toLong() },
            reset = value.optJSONObject("reset")?.let { WeeklyReset(DayOfWeek.of(it.getInt("day")), it.getString("at"), it.getString("zone")) },
        )

        private fun JSONArray?.objects(): List<JSONObject> = this?.let { array -> List(array.length()) { array.getJSONObject(it) } }.orEmpty()
        private fun JSONArray?.strings(): List<String> = this?.let { array -> List(array.length()) { array.getString(it) } }.orEmpty()
    }
}
