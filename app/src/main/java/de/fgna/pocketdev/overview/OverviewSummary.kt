package de.fgna.pocketdev.overview

import de.fgna.pocketdev.project.ApkApp

/** A project in one line: what is new, and the action next to it. [app] is set if this is about one of several apps. */
data class OverviewLine(val reason: String, val action: Suggestion, val app: ApkApp? = null, val localApk: String? = null)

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
        return OverviewLine(if (about == null) reason else "${about.name}: $reason", own.suggestion(), urgent?.app, own.localApk)
    }

/** The projects in the order in which they matter; each group keeps the chosen order. The headline is null if the rows say it all. */
data class OverviewSummary(val new: List<ProjectOverview>, val unclear: List<ProjectOverview>, val current: List<ProjectOverview>, val headline: String?) {
    /** All projects, what needs attention first. */
    val all get() = new + unclear + current

    companion object {
        fun of(projects: List<ProjectOverview>): OverviewSummary {
            val (current, others) = projects.partition { it.overall == OverviewStatus.CURRENT }
            val (unclear, new) = others.partition { it.overall == OverviewStatus.UNKNOWN }
            val headline = if (projects.isEmpty()) "No projects yet" else "Everything is up to date".takeIf { others.isEmpty() }
            return OverviewSummary(new, unclear, current, headline)
        }
    }
}

/** Whether the name or the repository contains every word. Only what is already known is compared. */
fun ProjectOverview.matches(query: String): Boolean =
    query.split(' ').filter { it.isNotBlank() }.all { word -> name.contains(word, ignoreCase = true) || repository.orEmpty().contains(word, ignoreCase = true) }
