package de.fgna.pocketdev.agent

import android.content.Context
import de.fgna.pocketdev.project.ProjectCommandBuilder
import org.json.JSONArray
import org.json.JSONObject

enum class AgentType(val label: String, val command: String) {
    CLAUDE_CODE("Claude Code", "claude"),
    CODEX("Codex", "codex"),
    OTHER("Other", ""),
}

/** An AI tool that is installed on one server and started there in the SSH terminal. */
data class AgentProfile(
    val id: String,
    val name: String,
    val serverId: String,
    val type: AgentType,
    val command: String,
) {
    /** Null if the profile can be used, otherwise what to correct. */
    fun problem(): String? = when {
        name.isBlank() -> "Enter a name."
        command.isBlank() -> "Enter the command that starts the agent."
        // The command is typed into a terminal, where a second line would become input of the agent.
        command.any(Char::isISOControl) -> "The command must be a single line."
        program == null -> "Start with the name of the program."
        else -> null
    }

    /** The program without preceding variables such as LANG=C. */
    private val program: String?
        get() = command.trim().split(' ').firstOrNull { it.isNotBlank() && !Regex("[A-Za-z_][A-Za-z0-9_]*=.*").matches(it) }

    /** Looks for the program with the same PATH as the terminal, without starting an agent session. */
    fun checkCommand(): String {
        // Unquoted, so that ~/bin/tool works; everything a shell would interpret otherwise is refused.
        val tool = requireNotNull(program).also { require(Regex("[A-Za-z0-9_./~+@%-]+").matches(it)) { "Only a plain program name or path can be tested." } }
        val version = if (type == AgentType.OTHER) "" else "; $tool --version </dev/null 2>/dev/null | head -n 1"
        val script = "command -v $tool >/dev/null || exit 127; echo $FOUND$version"
        return "\"\${SHELL:-/bin/sh}\" -lic ${ProjectCommandBuilder.shellQuote(script)} </dev/null"
    }

    companion object {
        private const val FOUND = "POCKETDEV_AGENT_FOUND"

        /** Null if the program is missing, otherwise its version or an empty text. */
        fun foundVersion(output: String): String? {
            val lines = output.lines().map(String::trim)
            val index = lines.indexOf(FOUND)
            return if (index < 0) null else lines.drop(index + 1).firstOrNull(String::isNotBlank).orEmpty().take(60)
        }
    }
}

/** [selected] names the agent that the workspace offers, for each server. */
data class AgentCollection(val agents: List<AgentProfile> = emptyList(), val selected: Map<String, String> = emptyMap()) {
    fun on(serverId: String?): AgentProfile? =
        agents.filter { it.serverId == serverId }.let { list -> list.firstOrNull { it.id == selected[serverId] } ?: list.firstOrNull() }

    fun with(agent: AgentProfile): AgentCollection =
        copy(agents = if (agents.any { it.id == agent.id }) agents.map { if (it.id == agent.id) agent else it } else agents + agent)

    fun without(id: String): AgentCollection = AgentCollection(agents.filterNot { it.id == id }, selected.filterValues { it != id })
}

/** Stores no credentials: an agent signs in on its server. */
class AgentRepository(context: Context) {
    private val prefs = context.getSharedPreferences("pocketdev-agents", Context.MODE_PRIVATE)

    fun load(): AgentCollection = runCatching {
        val saved = JSONObject(prefs.getString(KEY, null) ?: return AgentCollection())
        val agents = saved.getJSONArray("agents")
        val selected = saved.getJSONObject("selected")
        AgentCollection(
            (0 until agents.length()).map(agents::getJSONObject).map {
                AgentProfile(
                    it.getString("id"), it.getString("name"), it.getString("serverId"),
                    AgentType.entries.firstOrNull { type -> type.name == it.getString("type") } ?: AgentType.OTHER, it.getString("command"),
                )
            },
            selected.keys().asSequence().associateWith(selected::getString),
        )
    }.getOrDefault(AgentCollection())

    fun save(collection: AgentCollection) {
        val agents = collection.agents.map {
            JSONObject().put("id", it.id).put("name", it.name).put("serverId", it.serverId).put("type", it.type.name).put("command", it.command)
        }
        prefs.edit().putString(KEY, JSONObject().put("agents", JSONArray(agents)).put("selected", JSONObject(collection.selected)).toString()).apply()
    }

    private companion object {
        const val KEY = "agents.v1"
    }
}
