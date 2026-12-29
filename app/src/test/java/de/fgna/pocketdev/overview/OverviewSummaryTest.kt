package de.fgna.pocketdev.overview

import androidx.compose.ui.semantics.SemanticsProperties
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import de.fgna.pocketdev.artifact.ArtifactDownloadState
import de.fgna.pocketdev.CheckState
import de.fgna.pocketdev.ssh.CommandUiState
import de.fgna.pocketdev.PocketDevState
import de.fgna.pocketdev.ServerConnection
import de.fgna.pocketdev.ServiceStatus
import de.fgna.pocketdev.SettingsMenu
import de.fgna.pocketdev.nightshift.NightshiftState
import de.fgna.pocketdev.nightshift.NightshiftBoard
import de.fgna.pocketdev.nightshift.NightshiftSetup
import org.json.JSONArray
import org.json.JSONObject
import de.fgna.pocketdev.project.ApkApp
import de.fgna.pocketdev.ssh.SshProfile
import de.fgna.pocketdev.ui.PocketDevTheme
import de.fgna.pocketdev.ui.SuggestedKey
import de.fgna.pocketdev.failureInWords
import de.fgna.pocketdev.workInWords
import de.fgna.pocketdev.workflow.ApkStage
import de.fgna.pocketdev.workflow.ApkWorkflow
import de.fgna.pocketdev.workflow.StageStatus
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class, qualifiers = "w411dp-h860dp-night-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class OverviewSummaryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val done = Step(StepState.CURRENT, "done")
    private val open = Step(StepState.PENDING, "open")
    private val steps = ProjectSteps(done, done, done)
    private val now = System.currentTimeMillis()

    private fun project(name: String, steps: ProjectSteps?, apps: List<AppSteps> = emptyList(), error: String? = null) =
        ProjectOverview(projectId = name, name = name, server = "devbox", android = true, steps = steps, apps = apps, error = error, mainAtMs = now, checkedAtMs = now)

    private val build = project("trail-map", steps.copy(build = open, install = open))
    private val radar = ApkApp("radar", "Radar", null)
    private val several = project(
        "weather", steps, listOf(AppSteps(ApkApp("app", "Weather", null), true, done, done), AppSteps(radar, true, done, open)),
    )
    private val blocked = project("diverged", steps.copy(sync = Step(StepState.BLOCKED, "Diverged from origin/main")))
    private val offline = project("offline", steps, error = "Server unreachable")
    private val current = listOf("notes", "pocketdev", "nightshift").map { project(it, steps) }

    private fun nightshift(active: Boolean = false, capacity: Boolean = false, status: String = "") = NightshiftState(
        enabled = true,
        board = NightshiftBoard.parse(JSONObject().put("cards", JSONArray()).put("repos", JSONArray(listOf("example/weather-app")))
            .put("run", JSONObject().put("active", active).put("status", status)).put("capacity", capacity), ""),
    )

    @Test fun anInterruptedCurrentProjectShowsOneReconnectActionBeforeOtherSuggestions() {
        val row = current.first()
        val job = de.fgna.pocketdev.workflow.ApkCheckpoint(java.util.UUID.randomUUID().toString(), ApkStage.BUILD, "", "hash", "source", "tools", true)
        var recovery by mutableStateOf(de.fgna.pocketdev.data.ApkRecovery(checkpoint = job))
        val clicked = mutableListOf<String>()
        compose.setContent {
            PocketDevTheme {
                OverviewContent(OverviewState(listOf(row, build)), {}, {}, { id, _ -> clicked += id }, {}, {}, { _, _ -> }, {}, {},
                    recoveries = mapOf(row.projectId to recovery))
            }
        }
        compose.onNodeWithText("Interrupted Get APK · Build").assertExists()
        compose.onNodeWithText("Reconnect Get APK").performClick()
        assertEquals(listOf(row.projectId), clicked)
        recovery = recovery.copy(problem = "Get APK recovery metadata is unavailable. The server command may still be running.")
        compose.onNodeWithText("Reconnect Get APK").assertDoesNotExist()
        compose.onNodeWithText("Dismiss recovery").assertExists()
        compose.onNodeWithText(recovery.message).assertExists()
    }

    @Test fun activeNightshiftShowsStatusAndOpensTheRunQuietly() {
        var state by mutableStateOf(nightshift(active = true, status = "example/weather-app issue #12: testing (2/3)"))
        val opened = mutableListOf<Boolean>()
        compose.setContent {
            PocketDevTheme {
                OverviewContent(OverviewState(listOf(build)), {}, {}, { _, _ -> }, {}, {}, { _, _ -> }, {}, {},
                    nightshift = state, onNightshift = { opened += it })
            }
        }
        compose.onNodeWithText("Nightshift: run active").assertExists()
        compose.onNodeWithText("example/weather-app issue #12: testing (2/3)").assertExists().performClick()
        assertEquals(listOf(false), opened)
        compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(1)
        state = nightshift(active = true).copy(loading = true)
        compose.onNodeWithText("Starting…").assertExists()
        state = state.copy(board = state.board!!.copy(items = NightshiftBoard.parse(JSONObject().put("cards", JSONArray().put(
            JSONObject().put("repo", "example/weather-app").put("number", 12).put("title", "Add forecasts").put("column", "running").put("step", "testing"),
        ).put(JSONObject().put("repo", "example/notes").put("number", 8).put("title", "Add search").put("column", "running").put("step", "writing"))), "").items))
        compose.onNodeWithText("example/weather-app #12: Add forecasts").assertExists()
        compose.onNodeWithText("example/notes #8: Add search").assertExists()
        compose.onNodeWithText("Testing").assertExists()
        compose.onNodeWithText("Writing the change").assertExists()
        state = state.copy(board = state.board!!.copy(status = "testing c8813ae24b71: Unit tests", items = state.board!!.items.map { it.copy(step = null) }))
        compose.onNodeWithText("testing c8813ae24b71: Unit tests").assertExists()
        compose.onNodeWithText("Preparing the change").assertDoesNotExist()
        compose.onNodeWithText("Nightshift: Working on 2 issues").assertExists().performClick()
        assertEquals(listOf(false, false), opened)
        state = state.copy(enabled = false)
        compose.onNodeWithText("Nightshift: Working on 2 issues").assertDoesNotExist()
        compose.onNodeWithText("Nightshift: run active").assertDoesNotExist()
        state = nightshift()
        compose.onNodeWithText("Nightshift: run active").assertDoesNotExist()
        compose.onNodeWithText("Get APK").assertExists()
    }

    @Test fun idleCapacityOffersTheQueueAndUnknownOrDisabledNightshiftStaysQuiet() {
        val available = nightshift(capacity = true)
        var state by mutableStateOf(available)
        val opened = mutableListOf<Boolean>()
        val notice = "Nightshift: capacity available — queue issues"
        compose.setContent {
            PocketDevTheme {
                OverviewContent(OverviewState(listOf(current[0])), {}, {}, { _, _ -> }, {}, {}, { _, _ -> }, {}, {},
                    nightshift = state, onNightshift = { opened += it })
            }
        }
        compose.onNodeWithText(notice).assertExists().performClick()
        assertEquals(listOf(true), opened)
        compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(1)
        val projectBounds = compose.onNodeWithText(current[0].name).fetchSemanticsNode().boundsInRoot
        state = available.copy(loading = true)
        compose.onNodeWithText(notice).assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(listOf(true, true), opened)
        assertEquals(projectBounds, compose.onNodeWithText(current[0].name).fetchSemanticsNode().boundsInRoot)
        state = available
        assertEquals(projectBounds, compose.onNodeWithText(current[0].name).fetchSemanticsNode().boundsInRoot)
        for (hidden in listOf(
            nightshift(), available.copy(enabled = false), available.copy(board = null), available.copy(board = null, loading = true),
            available.copy(setup = NightshiftSetup.MISSING), available.copy(setup = NightshiftSetup.EMPTY),
            available.copy(error = "Server unavailable"), available.copy(acting = true),
            available.copy(board = available.board!!.copy(repositories = emptyList())),
        )) {
            state = hidden
            compose.onNodeWithText(notice).assertDoesNotExist()
            compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(0)
        }
    }

    private fun picture(name: String) = System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val missing = project("trail-map", ProjectSteps(Step(StepState.UNKNOWN, "The project folder does not exist on the server"), open, open, folderMissing = true))

    /** #447: both ways out are offered where the problem is shown. */
    @Test fun aMissingFolderIsClonedOrChanged() {
        val asked = mutableListOf<String>()
        var row by mutableStateOf(missing.copy(repository = "example/trail-map"))
        compose.setContent { PocketDevTheme { OverviewContent(OverviewState(listOf(row)), {}, {}, { _, _ -> }, {}, {}, { _, _ -> }, {}, {},
            onClone = { asked += "clone $it" }, onEdit = { asked += "edit $it" }) } }
        fun suggested(text: String) {
            compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(1)
            compose.onNode(hasText(text) and SemanticsMatcher.expectValue(SuggestedKey, true)).assertExists()
        }
        picture("missing-folder")
        suggested("Clone repository")
        compose.onNodeWithText("Clone repository").performClick()
        compose.onNodeWithText("Change folder").performClick()
        assertEquals(listOf("clone trail-map", "edit trail-map"), asked)
        for (other in listOf("Pull main", "Get APK")) compose.onNodeWithText(other).assertDoesNotExist()
        row = missing
        suggested("Change folder")
        compose.onNodeWithText("Clone repository").assertDoesNotExist()
        for (unclear in listOf(missing.copy(checking = true), missing.copy(error = "Server unreachable"), project("trail-map", steps))) {
            row = unclear
            compose.onNodeWithText("Change folder").assertDoesNotExist()
        }
    }

    @Test fun anEmptyOverviewOffersTheFirstStep() {
        var started = 0
        var server by mutableStateOf(true)
        compose.setContent { PocketDevTheme { OverviewContent(OverviewState(), {}, {}, { _, _ -> }, {}, {}, { _, _ -> }, {}, {}, hasServer = server, onStart = { started++ }) } }
        picture("empty-overview")
        compose.onNodeWithText("Add a project").performClick()
        server = false
        compose.onNodeWithText("Set up a server").performClick()
        assertEquals(2, started)
        compose.onNodeWithText("Refresh").assertDoesNotExist()
        for (icon in listOf("Sort projects", "Search projects")) compose.onNodeWithContentDescription(icon).assertDoesNotExist()
    }

    /** #442: nothing is unfolded or checked to find a project. */
    @Test fun aProjectIsFoundByNameOrRepository() {
        val many = (1..32).map { project("tool-$it", steps).copy(repository = "example/tool-$it") } +
            project("Notes", steps).copy(projectId = "notes-a", repository = "example/garden", server = "devbox") +
            project("Notes", steps).copy(projectId = "notes-b", server = "attic") + build
        val opened = mutableListOf<String>()
        var checks = 0
        compose.setContent { PocketDevTheme { OverviewContent(OverviewState(many), {}, { opened += it }, { _, _ -> }, {}, {}, { _, _ -> }, {}, { checks++ }) } }
        compose.onNodeWithText("34 more are up to date").assertExists()
        compose.onNodeWithContentDescription("Search projects").performClick()
        val field = compose.onNode(hasSetTextAction())
        // Without a query, the page stays as it was.
        compose.onNodeWithText("34 more are up to date").assertExists()
        field.performTextInput("GARDEN")
        compose.onNodeWithText("trail-map").assertDoesNotExist()
        compose.onNodeWithText("Notes").performClick()
        field.performTextReplacement(" notes ")
        picture("search")
        compose.onNodeWithText("devbox").assertExists()
        compose.onNodeWithText("attic").performClick()
        assertEquals(listOf("notes-a", "notes-b"), opened)
        // What needs something still comes first, with its action.
        field.performTextReplacement("t")
        assertEquals(listOf("trail-map"), compose.onAllNodes(hasText("trail-map") or hasText("tool-1")).fetchSemanticsNodes().take(1).map { it.config[SemanticsProperties.Text].first().text })
        compose.onNodeWithText("Get APK").assertExists()
        field.performTextReplacement("nowhere")
        compose.onNodeWithText("No project matches “nowhere”.").assertExists()
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithText("34 more are up to date").assertExists()
        assertEquals(0, checks)
    }

    /** #390: a number above the rows only raises the question which of them it counts. */
    @Test fun aSentenceIsOnlyThereIfNoRowNeedsAnything() {
        fun headline(vararg projects: ProjectOverview) = OverviewSummary.of(projects.toList()).headline
        assertEquals("No projects yet", headline())
        assertEquals("Everything is up to date", headline(*current.toTypedArray()))
        for (open in listOf(build, several, blocked, offline)) assertEquals(null, headline(open, current[0]))
    }

    @Test fun aLineNamesTheReasonAndTheApp() {
        assertEquals(OverviewLine("Latest APK is not built yet", Suggestion.GET_APK), build.line)
        assertEquals(OverviewLine("Radar: Latest APK is not installed yet", Suggestion.INSTALL, radar), several.line)
        assertEquals(OverviewLine("Diverged from origin/main", Suggestion.NONE), blocked.line)
        assertEquals(OverviewLine("Server unreachable", Suggestion.NONE), offline.line)
        assertEquals("No idea", project("x", steps.copy(install = Step(StepState.UNKNOWN, "No idea"))).line.reason)
        // New commits concern the whole project, not one of its apps.
        assertEquals("1 new commit on main", several.copy(steps = steps.copy(sync = open, missing = 1)).line.reason)
    }

    @Test fun incomingPullRequestsStayCompactAndCanBeExpandedAndOpened() {
        val pulls = listOf(IncomingPullRequest(12, "Rain forecasts"), IncomingPullRequest(13, "Snow forecasts"),
            IncomingPullRequest(14, "A longer title for detailed forecasts on the map"))
        var row by mutableStateOf(project("weather", steps.copy(sync = Step(StepState.PENDING, "3 commits of origin/main missing"), missing = 3))
            .copy(incomingPullRequests = pulls, pullRequestsUrl = "https://github.com/example/weather-app/pulls"))
        compose.setContent {
            PocketDevTheme { OverviewContent(OverviewState(listOf(row)), {}, {}, { _, _ -> }, {}, {}, { _, _ -> }, {}, {}) }
        }
        compose.onNodeWithText("3 new commits on main").assertExists()
        compose.onNodeWithText("#12 · Rain forecasts").assertDoesNotExist()
        compose.onNodeWithContentDescription("Details of weather").performClick()
        compose.onNodeWithText("Sync · 3 commits of origin/main missing").assertExists()
        compose.onNodeWithText("#12 · Rain forecasts").assertIsDisplayed()
        compose.onNodeWithText("#13 · Snow forecasts").assertIsDisplayed()
        compose.onNodeWithText("#14 · ${pulls[2].title}").assertDoesNotExist()
        compose.onNodeWithText("Show all 3 pull requests").performClick()
        compose.onNodeWithText("#14 · ${pulls[2].title}").performClick()
        val intent = org.robolectric.Shadows.shadowOf(compose.activity).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
        assertEquals("https://github.com/example/weather-app/pull/14", intent.dataString)
        compose.onNodeWithText("Show fewer pull requests").performClick()
        compose.onNodeWithText("#14 · ${pulls[2].title}").assertDoesNotExist()
        row = row.copy(incomingPullRequests = pulls.take(1))
        compose.onNodeWithText("#12 · Rain forecasts").assertExists()
        compose.onNodeWithText("Show all 3 pull requests").assertDoesNotExist()
        row = row.copy(incomingPullRequests = emptyList())
        compose.onNodeWithText("#12 · Rain forecasts").assertDoesNotExist()
        compose.onNodeWithText("Sync · 3 commits of origin/main missing").assertExists()
        compose.onNodeWithText("3 new commits on main").assertExists()
    }

    @Test fun whatIsNewComesFirstWithItsNextStepHighlighted() {
        val got = mutableListOf<Pair<String, ApkApp?>>()
        val opened = mutableListOf<String>()
        compose.setContent {
            PocketDevTheme { OverviewContent(OverviewState(listOf(current[0], build, several, offline, current[1], current[2])), {}, { opened += it }, { id, app -> got += id to app }, {}, {}, { _, _ -> }, {}, {}) }
        }
        compose.onAllNodes(hasText("something new", substring = true)).assertCountEquals(0)
        // Each project that needs it, and none of the others.
        compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(2)
        compose.onAllNodes(hasText("Get APK") and hasClickAction()).assertCountEquals(2)
        picture("overview-new")
        repeat(2) { compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true))[it].performClick() }
        assertEquals(listOf("trail-map" to null, "weather" to radar), got)

        compose.onNodeWithText("notes").assertDoesNotExist()
        compose.onNodeWithText("3 more are up to date").performClick()
        compose.onNodeWithText("notes").performClick()
        assertEquals(listOf("notes"), opened)
        compose.onNodeWithText("Sync · done").assertDoesNotExist()
        compose.onNodeWithContentDescription("Details of trail-map").performClick()
        compose.onNodeWithText("Sync · done").assertExists()
        compose.onNodeWithText("Build · open").assertExists()
    }

    @Test fun installPendingOpensTheUrgentAppsVerifiedDownload() {
        val apk = "/cache/radar.apk"
        val downloaded = several.copy(
            localApk = "/cache/weather.apk",
            apps = several.apps.map { if (it.app == radar) it.copy(localApk = apk) else it },
        )
        var row by mutableStateOf(downloaded)
        val opened = mutableListOf<Pair<String, String>>()
        val retrieved = mutableListOf<Pair<String, ApkApp?>>()
        compose.setContent {
            PocketDevTheme {
                OverviewContent(
                    OverviewState(listOf(row)), {}, {}, { id, app -> retrieved += id to app }, {}, {}, { _, _ -> }, {}, {},
                    onOpenApk = { id, path -> opened += id to path },
                )
            }
        }
        compose.onNode(hasText("Open APK") and SemanticsMatcher.expectValue(SuggestedKey, true)).performClick()
        assertEquals(listOf("weather" to apk), opened)
        assertEquals(emptyList<Pair<String, ApkApp?>>(), retrieved)

        // The selected app's download cannot stand in for the urgent app's missing download.
        row = downloaded.copy(apps = several.apps)
        compose.onNodeWithText("Open APK").assertDoesNotExist()
        compose.onNode(hasText("Get APK") and SemanticsMatcher.expectValue(SuggestedKey, true)).performClick()
        assertEquals(listOf("weather" to radar), retrieved)

        row = downloaded.copy(apps = downloaded.apps.map { it.copy(install = done) })
        compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(0)
    }

    /** #287 */
    @Test fun whatRunsIsShownInsteadOfAnAction() {
        val stages = ApkWorkflow().with(ApkStage.CHECK, StageStatus.PASSED).with(ApkStage.BUILD, StageStatus.RUNNING)
        val busy = CommandUiState(command = "", running = true)
        assertEquals("Getting APK: Build", workInWords(busy, ArtifactDownloadState(), stages))
        assertEquals("Updating server: Check changes", workInWords(busy, ArtifactDownloadState(), ApkWorkflow.serverUpdate().with(ApkStage.CHECK, StageStatus.RUNNING)))
        assertEquals("Running tests", workInWords(busy, ArtifactDownloadState(), ApkWorkflow.of(emptyMap(), buildApk = false).with(ApkStage.TEST, StageStatus.RUNNING)))
        assertEquals("Running command", workInWords(busy, ArtifactDownloadState(), ApkWorkflow().with(ApkStage.BUILD, StageStatus.FAILED)))
        assertEquals(null, workInWords(CommandUiState(command = ""), ArtifactDownloadState(), ApkWorkflow().with(ApkStage.BUILD, StageStatus.FAILED)))

        var work by mutableStateOf(mapOf("trail-map" to "Getting APK: Build", "weather" to "Downloading APK", "notes" to "Running command"))
        compose.mainClock.autoAdvance = false // the progress symbol never rests
        compose.setContent { PocketDevTheme { OverviewContent(OverviewState(listOf(build, several) + current), {}, {}, { _, _ -> }, {}, {}, { _, _ -> }, {}, {}, work) } }
        compose.mainClock.advanceTimeBy(500)
        for (text in work.values) compose.onNodeWithText(text).assertExists()
        compose.onNodeWithText("2 more are up to date").assertExists()
        compose.onAllNodes(hasText("Get APK")).assertCountEquals(0)
        compose.onNodeWithContentDescription("Details of weather").performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onAllNodes(hasText("Get APK")).assertCountEquals(0)
        compose.onNodeWithContentDescription("Hide details of weather").performClick()
        compose.mainClock.advanceTimeBy(500)
        picture("overview-work")
        work = emptyMap()
        compose.mainClock.advanceTimeBy(500)
        compose.onAllNodes(hasText("Get APK")).assertCountEquals(2)
        compose.onNodeWithText("3 more are up to date").assertExists()
    }

    /** #394 */
    @Test fun aServerUpdateShowsItsStepAndOffersNothingUntilItsResultIsKnown() {
        val busy = CommandUiState(command = "", running = true)
        val updating = ApkWorkflow.serverUpdate().with(ApkStage.CHECK, StageStatus.PASSED).with(ApkStage.UPDATE, StageStatus.RUNNING)
        val failed = updating.with(ApkStage.UPDATE, StageStatus.FAILED)
        assertEquals("Updating server: Run update", workInWords(busy, ArtifactDownloadState(), updating))
        assertEquals(null, failureInWords(updating))
        assertEquals("Update server failed: Run update", failureInWords(failed))
        assertEquals("Update server failed: Run update. Busy, try again later.", failureInWords(updating.with(ApkStage.UPDATE, StageStatus.FAILED, "Busy, try again later.")))
        assertEquals("Get APK failed: Build", failureInWords(ApkWorkflow().with(ApkStage.BUILD, StageStatus.FAILED)))
        assertEquals(null, failureInWords(ApkWorkflow.of(emptyMap(), buildApk = false).with(ApkStage.TEST, StageStatus.FAILED)))

        val outdated = project("game", steps.copy(server = Step(StepState.PENDING, "Server runs an older version")))
        var row by mutableStateOf(outdated)
        var work by mutableStateOf(mapOf<String, String>())
        var failures by mutableStateOf(mapOf<String, String>())
        compose.mainClock.autoAdvance = false // the progress symbol never rests
        compose.setContent { PocketDevTheme { OverviewContent(OverviewState(listOf(row)), {}, {}, { _, _ -> }, {}, {}, { _, _ -> }, {}, {}, work, failures = failures) } }
        fun buttons(count: Int) {
            compose.waitForIdle() // the changed values reach the page
            compose.mainClock.advanceTimeBy(500)
            compose.onAllNodes(hasText("Update server") and hasClickAction()).assertCountEquals(count)
        }
        buttons(1)
        work = mapOf("game" to "Updating server: Run update")
        buttons(0)
        compose.onNodeWithText("Updating server: Run update").assertExists()
        picture("overview-server-update")
        work = emptyMap()
        row = outdated.copy(checking = true)
        buttons(0)
        compose.onNodeWithText("Checking…").assertExists()
        row = outdated
        failures = mapOf("game" to "Update server failed: Run update")
        buttons(1)
        compose.onNodeWithText("Update server failed: Run update").assertExists()
    }

    /** #399 */
    @Test fun anOldErrorIsHiddenWhileTheProjectIsCheckedAgain() {
        var row by mutableStateOf(offline.copy(checking = true))
        compose.mainClock.autoAdvance = false // the progress symbol never rests
        compose.setContent { PocketDevTheme { OverviewContent(OverviewState(listOf(row, build)), {}, {}, { _, _ -> }, {}, {}, { _, _ -> }, {}, {}, failures = mapOf("offline" to "Get APK failed: Tests")) } }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Checking…").assertExists()
        compose.onNode(hasText("unreachable", substring = true)).assertDoesNotExist()
        compose.onNodeWithText("Get APK failed: Tests").assertDoesNotExist()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertCountEquals(1)
        compose.onNodeWithText("Get APK").assertExists()
        picture("overview-checking")
        row = offline
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.onNode(hasText("unreachable", substring = true)).assertExists()
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertCountEquals(0)
    }

    /** #261: red is only for what needs a decision, and every open branch has its next step. */
    @Test fun openBranchesOfferTheirNextStep() {
        fun branch(name: String, text: String, next: Suggestion) = project(name, steps.copy(sync = Step(StepState.PENDING, text), branch = OwnBranch("feat/$name", next)))
        val rows = listOf(
            branch("trail-map", "feat/trail-map is not merged yet · pull request #12 · 3 commits of origin/main missing", Suggestion.CHECK_BRANCH),
            branch("weather", "feat/weather is not pushed yet · 1 commit of origin/main missing", Suggestion.PUSH_BRANCH),
            branch("notes", "feat/notes is already in origin/main", Suggestion.PULL),
            project("radio", steps.copy(sync = Step(StepState.BLOCKED, "feat/presets conflicts with origin/main in app/Player.kt"))),
        )
        val done = mutableListOf<Pair<String, OwnBranch>>()
        compose.setContent { PocketDevTheme { OverviewContent(OverviewState(rows), {}, {}, { _, _ -> }, {}, {}, { id, branch -> done += id to branch }, {}, {}) } }
        picture("overview-branches")
        compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(3)
        for (button in listOf("Check branch", "Push branch", "Pull main")) compose.onNodeWithText(button).performClick()
        assertEquals(rows.take(3).map { it.projectId to it.steps!!.branch }, done)
    }

    /** #328 */
    @Test fun editsInTheWayAreResolvedInsteadOfTryingAgain() {
        val rows = listOf(
            project("weather", steps.copy(sync = Step(StepState.BLOCKED, "Local edits in gradlew are in the way of 4 new commits", help = BranchHelp("main", false, canSetAside = true)))),
            project("notes", steps.copy(sync = open, missing = 1)),
        )
        val prepared = mutableListOf<Pair<String, String>>()
        val failures = rows.associate { it.projectId to "Get APK failed: Tests" }
        compose.setContent { PocketDevTheme { OverviewContent(OverviewState(rows), {}, {}, { _, _ -> }, {}, {}, { _, _ -> }, {}, {}, onPrepare = { id, command -> prepared += id to command }, failures = failures) } }
        picture("overview-edits")
        // The blocked project names its reason, the other one what failed.
        compose.onAllNodes(hasText("Get APK failed: Tests")).assertCountEquals(1)
        compose.onAllNodes(hasText("Get APK")).assertCountEquals(1)
        compose.onNodeWithText("Resolve").performClick()
        compose.onNodeWithText("Set edits aside and pull").performClick()
        assertEquals(listOf(rows[0].projectId to "git stash push --include-untracked && git pull --ff-only"), prepared)
    }

    /** #273 */
    @Test fun aProjectWithoutAnAppOffersToPull() {
        val tool = project("tool", steps.copy(sync = open, missing = 2)).copy(android = false)
        var pulled: OwnBranch? = null
        compose.setContent { PocketDevTheme { OverviewContent(OverviewState(listOf(tool)), {}, {}, { _, _ -> }, {}, {}, { _, branch -> pulled = branch }, {}, {}) } }
        compose.onNode(hasText("Pull main") and SemanticsMatcher.expectValue(SuggestedKey, true)).performClick()
        assertEquals(OwnBranch("main", Suggestion.PULL), pulled)
    }

    @Test fun moreNamesAServerThatIsNotConnected() {
        val opened = mutableListOf<String>()
        val state = PocketDevState(
            servers = listOf(SshProfile("devbox", username = "dev"), SshProfile("testbox", username = "dev", id = "two")),
            connections = mapOf("two" to ServerConnection(sshStatus = ServiceStatus(CheckState.FAILED))),
        )
        compose.setContent { PocketDevTheme { Surface(color = MaterialTheme.colorScheme.background) { SettingsMenu(state, NightshiftState(), 2, false, {}, { opened += it }, {}) } } }
        picture("more-new")
        compose.onNodeWithText("2 open").assertExists()
        compose.onNodeWithText("1 of 2 not connected").performClick()
        assertEquals(listOf("Servers"), opened)
    }
}
