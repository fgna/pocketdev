package de.fgna.pocketdev.overview

import de.fgna.pocketdev.project.ApkApp

/** A project in one line: what is new, and the action next to it. [app] is set if this is about one of several apps. */
data class OverviewLine(val reason: String, val action: Suggestion, val app: ApkApp? = null)

/** Its most urgent app decides for a project with several ones. */
val ProjectOverview.line: OverviewLine
    get() {
        val urgent = apps.filter { it.used }.minByOrNull { of(it).status }
        val own = urgent?.let(::of) ?: this
        val steps = own.steps
        val reason = when {
            own.error != null -> own.error
            steps == null -> "Not checked yet"
            own.status == OverviewStatus.BLOCKED || own.status == OverviewStatus.BRANCH -> steps.sync.text
            own.status == OverviewStatus.UNKNOWN -> listOfNotNull(steps.sync, steps.server, steps.build, steps.install).firstOrNull { it.state == StepState.UNKNOWN }?.text ?: own.headline
            else -> own.headline
        }
        // Only the stages after Sync belong to one app.
        val about = urgent?.app?.takeIf { own.error == null && steps != null && steps.sync.state == StepState.CURRENT && own.status != OverviewStatus.SERVER }
        return OverviewLine(if (about == null) reason else "${about.name}: $reason", own.suggestion(), urgent?.app)
    }

/** The projects in the order in which they matter; each group keeps the chosen order. */
data class OverviewSummary(val new: List<ProjectOverview>, val unclear: List<ProjectOverview>, val current: List<ProjectOverview>, val headline: String) {
    /** The only action that stands out. */
    val next: ProjectOverview? = new.firstOrNull { it.line.action != Suggestion.NONE && (it.line.action != Suggestion.PULL || it.status == OverviewStatus.BRANCH) }

    companion object {
        fun of(projects: List<ProjectOverview>): OverviewSummary {
            val (current, others) = projects.partition { it.overall == OverviewStatus.CURRENT }
            val (unclear, new) = others.partition { it.overall == OverviewStatus.UNKNOWN }
            fun count(number: Int, one: String, many: String) = if (number == 1) "1 project $one" else "$number projects $many"
            val headline = when {
                projects.isEmpty() -> "No projects yet"
                new.any { it.overall == OverviewStatus.BLOCKED } -> count(new.size, "needs attention", "need attention")
                new.isNotEmpty() -> count(new.size, "has something new", "have something new")
                unclear.any { it.checking && it.steps == null } -> "Checking…"
                unclear.isNotEmpty() -> count(unclear.size, "is unclear", "are unclear")
                else -> "Everything is up to date"
            }
            return OverviewSummary(new, unclear, current, headline)
        }
    }
}
