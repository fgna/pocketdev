package de.fgna.pocketdev.nightshift

import org.json.JSONArray
import org.json.JSONObject

enum class Column(val key: String, val label: String, val empty: String) {
    STOPPED("stopped", "Needs you", "Nothing needs you."),
    RUNNING("running", "Running", "Nothing is running."),
    QUEUED("queued", "Queued", "Nothing is queued. Queue items from Open."),
    OPEN("open", "Open", "No open items."),
    MERGED("merged", "Merged", "Nothing merged yet."),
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
    val next: Boolean,
    val minutes: Int?,
)

/** One limit of a subscription. */
data class QuotaWindow(val name: String, val used: Float, val resetsAtMs: Long?)

/** [maxUsd] is only set for an agent that is paid per use. */
data class Agent(val id: String, val windows: List<QuotaWindow>, val usd: Double, val maxUsd: Double?) {
    val label = when (id) { "claude" -> "Claude"; "codex" -> "Codex"; "local" -> "Local model"; "openrouter" -> "OpenRouter"; else -> id }
}

/** Empty means the default of the agent. With [review], it may also review its own work. */
data class AgentModels(val agent: Agent, val model: String, val review: String)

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
    /** Null if this version of Nightshift cannot change them. */
    val models: List<AgentModels>? = null,
) {
    fun count(column: Column) = items.count { it.column == column }

    companion object {
        const val AUTOMATIC = "auto"

        fun parse(json: JSONObject, log: String): NightshiftBoard {
            val roles = json.optJSONObject("roles") ?: JSONObject()
            val run = json.optJSONObject("run") ?: JSONObject()
            val day = json.optJSONObject("day") ?: JSONObject()
            val quota = json.optJSONObject("quota") ?: JSONObject()
            return NightshiftBoard(
                items = json.getJSONArray("cards").objects().mapNotNull(::item),
                repositories = json.optJSONArray("repos").strings(),
                problems = json.optJSONArray("errors").strings(),
                agents = quota.keys().asSequence().map { agent(it, quota.getJSONObject(it)) }.toList(),
                implementer = roles.optString("implementer", AUTOMATIC),
                reviewer = roles.optString("reviewer", AUTOMATIC),
                nightly = json.optString("nightly"),
                active = run.optBoolean("active"),
                status = run.optString("status"),
                mergedToday = day.optInt("merged"),
                stoppedToday = day.optInt("stopped"),
                log = log,
                models = json.optJSONObject("models")?.let { models ->
                    models.keys().asSequence().map { id ->
                        val chosen = models.getJSONObject(id)
                        AgentModels(Agent(id, emptyList(), 0.0, null), chosen.optString("model"), chosen.optString("review_model"))
                    }.toList()
                },
            )
        }

        private fun item(card: JSONObject): BoardItem? {
            val column = Column.entries.firstOrNull { it.key == card.optString("column") } ?: return null
            return BoardItem(
                repository = card.getString("repo"), number = card.getInt("number"), title = card.optString("title"),
                kind = card.optString("kind"), column = column, note = card.optString("note"),
                url = card.optString("url"), pullUrl = card.optString("pull_url"), labels = card.optJSONArray("labels").strings(),
                canQueue = card.optBoolean("can_queue"), ready = card.optBoolean("ready"), question = card.optBoolean("question"),
                next = card.optBoolean("next"), minutes = card.optDouble("minutes").takeUnless { it.isNaN() }?.let(Math::round)?.toInt(),
            )
        }

        private fun agent(id: String, value: JSONObject) = Agent(
            id = id,
            windows = value.optJSONArray("windows").objects().map { window ->
                QuotaWindow(
                    window.optString("name"), window.optDouble("used", 0.0).toFloat(),
                    window.optDouble("resets").takeUnless { it.isNaN() || it <= 0 }?.let { (it * 1000).toLong() },
                )
            },
            usd = value.optDouble("usd", 0.0),
            maxUsd = value.optDouble("max_usd").takeUnless { it.isNaN() },
        )

        private fun JSONArray?.objects(): List<JSONObject> = this?.let { array -> List(array.length()) { array.getJSONObject(it) } }.orEmpty()
        private fun JSONArray?.strings(): List<String> = this?.let { array -> List(array.length()) { array.getString(it) } }.orEmpty()
    }
}
