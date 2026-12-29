package de.fgna.pocketdev

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import com.sun.net.httpserver.HttpServer
import de.fgna.pocketdev.data.ProjectConfigRepository
import de.fgna.pocketdev.data.SshProfileRepository
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import de.fgna.pocketdev.nightshift.InstallNightshift
import de.fgna.pocketdev.nightshift.WaitingCard
import de.fgna.pocketdev.nightshift.NightshiftPackage
import de.fgna.pocketdev.nightshift.NightshiftScreen
import de.fgna.pocketdev.nightshift.NightshiftScreenState
import de.fgna.pocketdev.nightshift.NightshiftSetup
import de.fgna.pocketdev.nightshift.NightshiftState
import de.fgna.pocketdev.nightshift.NightshiftViewModel
import de.fgna.pocketdev.nightshift.NightshiftWatch
import de.fgna.pocketdev.nightshift.NightshiftWatchService
import de.fgna.pocketdev.nightshift.Agent
import de.fgna.pocketdev.nightshift.Column
import de.fgna.pocketdev.nightshift.NightshiftBoard
import de.fgna.pocketdev.nightshift.OpenSort
import de.fgna.pocketdev.nightshift.OwnerSteps
import de.fgna.pocketdev.nightshift.NightshiftScripts
import de.fgna.pocketdev.nightshift.QuotaWindow
import de.fgna.pocketdev.nightshift.Substitute
import de.fgna.pocketdev.nightshift.WeeklyReset
import de.fgna.pocketdev.nightshift.endInWords
import de.fgna.pocketdev.project.ProjectConfig
import de.fgna.pocketdev.ssh.LocalSshd
import de.fgna.pocketdev.ssh.SshjCommandExecutor
import de.fgna.pocketdev.ui.SuggestedKey
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

/** Real SSH and curl; the board behind them is made up. */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-night-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@ConscryptMode(ConscryptMode.Mode.OFF)
class NightshiftTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication()
    private val key = "key-that-stays-on-the-server"

    @Before fun prepare() {
        forgetEarlierApplication()
        FakeAndroidKeyStore.install()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun card(number: Int, column: String, title: String) = JSONObject().put("repo", "me/app").put("number", number).put("title", title)
        .put("column", column).put("kind", "Issue").put("url", "https://github.com/me/app/issues/$number").put("labels", JSONArray())
        .put("can_queue", column == "open").put("note", "").put("minutes", JSONObject.NULL).apply { if (column == "open") put("gap", "") }

    /** Keeps what a board keeps: columns, roles and whether a run is active. */
    private inner class FakeBoard : AutoCloseable {
        val repositories: File = File.createTempFile("repositories", "").apply { writeText("me/app\n"); deleteOnExit() }
        /** Repositories without automatic merging. */
        val manual: File = File.createTempFile("manual", "").apply { deleteOnExit() }
        val requests = CopyOnWriteArrayList<Pair<String, JSONObject>>()
        val cards = mutableListOf(
            card(1, "open", "Add a dark theme"),
            card(2, "stopped", "Rename the button").put("question", true).put("note", "Which \"name\" should it have?"),
            card(3, "stopped", "Update the parser").put("ready", true).put("note", "Merging is left to you.").put("pull_url", "https://github.com/me/app/pull/4").put("minutes", 12.4),
        )
        @Volatile var active = false
        var runId = "run-1"
        var stopAfterPr = false
        @Volatile var capacity = false
        /** A run that ends at once, as without capacity. */
        var endsAtOnce = false
        var codexUsed = 0.0
        /** An issue that cannot be queued. */
        var refused = 0
        /** When the limits of Claude were read, in seconds. */
        var readAt: Long? = null
        val monday = (System.currentTimeMillis() / 1000 + 3 * 86_400)
        @Volatile var nightly = ""
        val spareAt = monday + 3_600
        var version = NightshiftPackage.of(app).version
        /** Why the last run ended. */
        var ended = ""
        /** What the owner has set for Codex. */
        var reset: JSONObject? = null
        /** Null for versions that do not tell what an item costs. */
        var results: JSONObject? = JSONObject().put("weeks", JSONArray()).put("models", JSONArray())
        /** Null for versions that cannot start by themselves before capacity expires. */
        var spare: JSONObject? = JSONObject().put("on", false).put("note", "")
        val models = JSONObject().put("claude", JSONObject().put("model", "").put("review_model", "").put("models", JSONObject()))
        var roles = JSONObject().put("implementer", "auto").put("reviewer", "auto")
        /** Holds back answers about the board, but not to actions. */
        @Volatile var slow: java.util.concurrent.CountDownLatch? = null
        /** Holds a queue removal so its immediate feedback can be checked. */
        @Volatile var removing: java.util.concurrent.CountDownLatch? = null
        /** Requests for the board whose answer is decided, even if it is still held back. */
        val reads = java.util.concurrent.atomic.AtomicInteger()
        private val threads = java.util.concurrent.Executors.newCachedThreadPool()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = threads
            createContext("/") { exchange ->
                val body = exchange.requestBody.readBytes().decodeToString()
                if (exchange.requestURI.path == "/api/queue" && !JSONObject(body).getBoolean("queued")) removing?.await()
                val (status, answer) = if (exchange.requestHeaders.getFirst("X-Nightshift-Key") != key) 403 to JSONObject().put("error", "Wrong or missing key.")
                    else if (exchange.requestMethod == "GET") 200 to state().also { val gate = slow; reads.incrementAndGet(); gate?.await() }
                    else post(exchange.requestURI.path, JSONObject(body))
                val bytes = answer.toString().toByteArray()
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }
        val url = "http://127.0.0.1:${server.address.port}/#$key"

        @Synchronized fun state(): JSONObject {
            val windows = JSONArray().put(JSONObject().put("name", "5 h").put("used", 40.0).put("resets", 1_800_000_000)).put(JSONObject().put("name", "week").put("used", 71.0).put("resets", JSONObject.NULL))
            fun agent(windows: JSONArray) = JSONObject().put("windows", windows).put("usd", 0).put("max_usd", JSONObject.NULL)
            val queued = cards.filter { it.getString("column") == "queued" }
            cards.forEach { it.put("queue_position", queued.indexOf(it).takeIf { position -> position >= 0 } ?: JSONObject.NULL) }
            return JSONObject().put("queue_revision", queueRevision()).put("version", version).put("cards", JSONArray(cards)).put("repos", JSONArray(repositories.readLines())).put("manual", JSONArray(manual.readLines())).put("errors", JSONArray())
                .put("quota", JSONObject().put("claude", agent(windows).put("at", readAt ?: JSONObject.NULL)).put("codex", agent(if (codexUsed == 0.0) JSONArray() else JSONArray().put(JSONObject().put("name", "week").put("used", codexUsed).put("resets", monday).put("set", reset != null))).put("reset", reset ?: JSONObject.NULL)))
                .put("roles", roles).put("models", models).put("nightly", nightly).put("spare", spare).put("results", results).put("day", JSONObject().put("merged", 2).put("stopped", 1))
                .put("run", JSONObject().put("active", active).put("id", runId).put("stop_after_pr", active && stopAfterPr).put("status", if (active) "me/app issue #1: testing" else ended)).put("capacity", capacity)
        }

        private fun queueRevision() = cards.filter { it.getString("column") == "queued" }.joinToString { "${it.getString("repo")}#${it.getInt("number")}" }

        @Synchronized private fun post(path: String, body: JSONObject): Pair<Int, JSONObject> {
            requests += path to body
            when (path) {
                "/api/run" -> if (body.has("stop_after_pr")) {
                    if (!active || body.getString("id") != runId) return 400 to JSONObject().put("error", "This run has ended. Refresh the board.")
                    stopAfterPr = body.getBoolean("stop_after_pr")
                } else {
                    active = body.getBoolean("start") && !endsAtOnce
                    stopAfterPr = false
                }
                "/api/roles" -> if (body.getString("implementer") == body.getString("reviewer") && models.optJSONObject(body.getString("reviewer"))?.optString("review_model").isNullOrEmpty()) return 400 to JSONObject().put("error", "To review its own work, claude needs a review_model.") else roles = body
                "/api/models" -> models.put(body.getString("agent"), JSONObject().put("choices", models.optJSONObject(body.getString("agent"))?.optJSONArray("choices")).put("model", body.getString("model")).put("review_model", body.getString("review_model")).put("models", body.optJSONObject("models")))
                "/api/spare" -> spare = JSONObject().put("on", body.getBoolean("on")).put("note", if (body.getBoolean("on")) "Starts {at} to use up the week of Claude, if nothing else is used until then." else "").put("at", spareAt)
                "/api/reset" -> reset = body.takeIf { it.getString("at").isNotEmpty() }
                "/api/queue" -> {
                    if (body.getInt("number") == refused) return 400 to JSONObject().put("error", "This item is closed.")
                    val item = cards.first { it.getInt("number") == body.getInt("number") }
                    if (body.getBoolean("queued") && item.getString("column") != "queued") { cards.remove(item); cards.add(item) }
                    item.put("column", if (body.getBoolean("queued")) "queued" else "open").put("question", false)
                }
                "/api/move" -> {
                    if (body.getString("revision") != queueRevision()) return 400 to JSONObject().put("error", "The queue changed. Refresh the board and try again.")
                    val queued = cards.filter { it.getString("column") == "queued" }
                    val item = queued.first { it.getInt("number") == body.getInt("number") && it.getString("repo") == body.getString("repo") }
                    val other = queued[queued.indexOf(item) + body.getInt("direction")]
                    val a = cards.indexOf(item); val b = cards.indexOf(other)
                    cards[a] = other; cards[b] = item
                }
                "/api/dismiss" -> if (body.getInt("number") == refused) return 400 to JSONObject().put("error", "Dismiss failed.") else cards.first { it.getInt("number") == body.getInt("number") }.put("column", "open").put("ready", false).put("question", false).put("note", "")
                "/api/merge" -> cards.first { it.getInt("number") == body.getInt("number") }.put("column", "merged").put("ready", false)
            }
            return 200 to JSONObject()
        }

        override fun close() {
            slow?.countDown()
            removing?.countDown()
            server.stop(0)
            threads.shutdown()
        }
    }

    private fun install(sshd: LocalSshd, script: String) = File(sshd.home, ".local/bin/nightshift").apply {
        parentFile!!.mkdirs(); writeText("#!/bin/sh\n$script\n"); setExecutable(true, false)
    }

    @Test fun overviewReadsNightshiftAndOpensTheRunOrQueue(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            NightshiftWatch.preferences(app).edit().putBoolean("enabled", true).commit()
            board.active = true
            ActivityScenario.launch(InteractiveMainActivity::class.java).use {
                fun click(text: String) {
                    val button = hasText(text) and hasClickAction() and isEnabled()
                    compose.waitUntilAtLeastOneExists(button, 90_000)
                    compose.onNode(button).performClick()
                }
                click("Overview")
                click("Nightshift: run active")
                compose.waitUntilAtLeastOneExists(hasText("A run is active"), 90_000)
                compose.onNodeWithText("Stop run").assertIsEnabled()
                board.active = false
                board.capacity = true
                click("Overview")
                click("Nightshift: capacity available — queue issues")
                compose.waitUntilAtLeastOneExists(hasText("Select all"), 90_000)
                compose.onNode(hasText("Queue") and hasClickAction()).assertIsNotEnabled()
                assertTrue("Opening the queue does not choose or queue work", board.requests.isEmpty())
            }
        }
    }

    @Test fun gracefulStopIsShownAfterReconnectCanBeCancelledAndKeepsImmediateStop(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            board.active = true
            board.cards.clear()
            board.cards += card(7, "running", "Current PR")
            board.cards += card(8, "queued", "Later")
            val model = NightshiftViewModel(app)
            model.setEnabled(true)
            ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { it.setContent {
                    val state by model.state.collectAsState()
                    de.fgna.pocketdev.ui.PocketDevTheme {
                        androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) {
                            NightshiftScreen(model, state, emptyList(), {})
                        }
                    }
                } }
                fun waitFor(text: String) = compose.waitUntilAtLeastOneExists(hasText(text), 90_000)
                fun await(condition: () -> Boolean) = compose.waitUntil(90_000) {
                    compose.onAllNodes(isRoot()).fetchSemanticsNodes()
                    condition()
                }
                fun click(text: String) {
                    waitFor(text)
                    compose.onNodeWithText(text).performClick()
                }
                model.refresh()
                click("Stop after this PR")
                waitFor("Stopping after current PR")
                await { !model.state.value.acting }
                compose.onNodeWithText("Stop run").assertIsEnabled()
                assertEquals("/api/run", board.requests.single().first)
                assertEquals("run-1", board.requests.single().second.getString("id"))
                assertTrue(board.requests.single().second.getBoolean("stop_after_pr"))
                assertTrue(model.state.value.board!!.active)
                assertEquals(Column.QUEUED, model.state.value.board!!.items.last().column)
                // A fresh model reads the runner's request rather than relying on local UI state.
                val reconnected = NightshiftViewModel(app)
                reconnected.refresh()
                await { reconnected.state.value.board?.stopAfterPr == true }
                click("Cancel stop after this PR")
                await { !model.state.value.acting && model.state.value.board?.stopAfterPr == false }
                assertFalse(board.requests[1].second.getBoolean("stop_after_pr"))
                click("Stop run")
                waitFor("No run is active")
                assertFalse(board.requests[2].second.getBoolean("start"))
                // #397: an older version on the server names no run and does not know the request.
                board.runId = ""
                board.active = true
                model.refresh()
                waitFor("Working on 1 issue")
                compose.onNodeWithText("Stop run").assertIsEnabled()
                compose.onNodeWithText("Stop after this PR").assertDoesNotExist()
                compose.onNodeWithText("Cancel stop after this PR").assertDoesNotExist()
            }
        }
    }

    @Test fun plannedStopKeepsSuccessfulAndBlockedResultsSeparateFromTheRunRequest() = FakeBoard().use { fake ->
        for (outcome in listOf("merged", "stopped")) {
            fake.active = false
            fake.stopAfterPr = true
            fake.ended = "Stopped after current PR."
            fake.cards.clear()
            fake.cards += card(7, outcome, "Current PR").put("note", if (outcome == "stopped") "GitHub does not allow the merge." else "")
            fake.cards += card(8, "queued", "Later")
            val board = NightshiftBoard.parse(fake.state(), "Run ended: Stopped after current PR.")
            assertFalse(board.active)
            assertFalse(board.stopAfterPr)
            assertEquals("Stopped after current PR.", board.whyEnded)
            assertEquals(if (outcome == "merged") Column.MERGED else Column.STOPPED, board.items.first().column)
            assertEquals(Column.QUEUED, board.items.last().column)
            assertEquals(1, board.stoppedToday) // the planned stop adds no failed item
        }
    }

    @Test
    fun boardTitlesAndPullNumbersOpenTheirExactGitHubPagesInEveryColumn() = FakeBoard().use { fake ->
        fake.repositories.writeText("example/weather-app\nexample/maps\n")
        fake.cards.clear()
        Column.entries.forEachIndexed { index, column ->
            val number = 40 + index
            fake.cards += card(number, column.key, "${column.label} issue")
                .put("repo", "example/weather-app").put("url", "https://github.com/example/weather-app/issues/$number")
                .put("pull_url", "https://github.com/example/weather-app/pull/${number + 10}")
            fake.cards += card(number, column.key, "${column.label} PR")
                .put("repo", "example/maps").put("kind", "PR").put("url", "https://github.com/example/maps/pull/$number")
        }
        val board = NightshiftBoard.parse(fake.state(), "")
        val model = NightshiftViewModel(app)
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme {
                androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) {
                    NightshiftScreen(model, NightshiftState(enabled = true, board = board), emptyList(), {})
                }
            } } }
            val list = compose.onNode(hasScrollToIndexAction())
            fun open(text: String, url: String) {
                list.performScrollToNode(hasText(text))
                compose.onNodeWithText(text).assertHasClickAction().performClick()
                val intent = Shadows.shadowOf(app).nextStartedActivity
                assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
                assertEquals(url, intent.dataString)
                assertTrue("Opening a reference must not change a board item", fake.requests.isEmpty())
            }
            Column.entries.forEach { column ->
                if (column != Column.STOPPED) {
                    list.performScrollToIndex(1)
                    compose.onNodeWithText("${column.label} 2").performScrollTo().performClick()
                }
                val issue = board.items.single { it.column == column && it.kind == "Issue" }
                val pull = board.items.single { it.column == column && it.kind == "PR" }
                open(issue.title, issue.url)
                open("PR #${issue.number + 10}", issue.pullUrl)
                open(pull.title, pull.url)
                // Repositories can share issue numbers, and sorting can put either card first.
                compose.onNode(hasContentDescription("Options for #${pull.number}") and hasParent(hasAnyDescendant(hasText(pull.title)))).performClick()
                compose.onNodeWithText("Open on GitHub").performClick()
                assertEquals(pull.url, Shadows.shadowOf(app).nextStartedActivity.dataString)
            }
            assertTrue(fake.requests.isEmpty())
        }
    }

    @Test fun missingAndInvalidBoardLinksDoNotCrashOrChangeItems() = FakeBoard().use { fake ->
        val base = NightshiftBoard.parse(fake.state(), "").items[1]
        var item by androidx.compose.runtime.mutableStateOf(base)
        val model = NightshiftViewModel(app)
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme {
                WaitingCard(item, true, false, model) {}
            } } }
            for (url in listOf("", "not a URL", "http://github.com/example/weather-app/issues/42")) {
                item = base.copy(url = url, pullUrl = "")
                compose.onNodeWithText(item.title).assertHasClickAction().performClick()
                compose.onNodeWithText("Pull request").assertDoesNotExist()
                assertEquals(null, Shadows.shadowOf(app).nextStartedActivity)
            }
            item = base.copy(pullUrl = "not a PR link")
            compose.onNodeWithText("Pull request").performClick()
            assertEquals(null, Shadows.shadowOf(app).nextStartedActivity)
            compose.onNodeWithText("Answer").assertIsNotEnabled()
            assertTrue(fake.requests.isEmpty())
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h914dp-night-420dpi")
    fun stoppedCardsAreCompactWithExpandableRetryDetailsAndSecondaryActions() = FakeBoard().use { fake ->
        val item = NightshiftBoard.parse(fake.state(), "").items[1].copy(
            repository = "example/weather-app", number = 42, question = false,
            title = "Keep a long issue title readable when the stopped card is shown on a narrow phone screen",
            note = "Tests failed.\nThe parser rejected the input.\nThe full diagnostic remains available in the details.",
            model = "test-model", minutes = 19, used = 4.0, labels = listOf("enhancement"),
            url = "https://github.com/example/weather-app/issues/42", pullUrl = "https://github.com/example/weather-app/pull/43",
        )
        val metadata = "weather-app · Issue #42 · 19 min · test-model · about 4 % of the week · enhancement"
        var acting by androidx.compose.runtime.mutableStateOf(false)
        val model = NightshiftViewModel(app)
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Box(Modifier.testTag("stopped-card")) { WaitingCard(item, acting, false, model) {} }
                }
            } } }
            fun menu() = compose.onNodeWithContentDescription("Options for #42").performScrollTo().performClick()
            fun layout(text: String): TextLayoutResult {
                val results = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
                return results.single()
            }
            compose.onNodeWithText("example/weather-app #42").assertIsDisplayed()
            assertTrue("Long titles must wrap", layout(item.title).lineCount > 1)
            assertFalse("The whole title must remain readable", layout(item.title).hasVisualOverflow)
            assertEquals(2, layout(item.note).lineCount)
            assertTrue("Verbose failures are shortened until expanded", layout(item.note).isLineEllipsized(1))
            val collapsedHeight = compose.onNodeWithTag("stopped-card").getUnclippedBoundsInRoot().height
            assertTrue("The collapsed card should fit in 260 dp: $collapsedHeight", collapsedHeight <= 260.dp)
            for (action in listOf("Try again", "Dismiss")) {
                compose.onNodeWithText(action).assertIsEnabled().assertTouchHeightIsEqualTo(48.dp).assertWidthIsAtLeast(48.dp)
            }
            compose.onNodeWithContentDescription("Options for #42").assertTouchHeightIsEqualTo(48.dp).assertTouchWidthIsEqualTo(48.dp)
            compose.onNode(hasText("Try again") and hasClickAction()).assert(SemanticsMatcher.expectValue(SuggestedKey, false))
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithText("Becomes a comment on GitHub.").assertDoesNotExist()
            compose.onNodeWithText(metadata).assertDoesNotExist()
            for (action in listOf("Copy task", "Open on GitHub", "Pull request")) compose.onNodeWithText(action).assertDoesNotExist()

            menu()
            compose.onNodeWithText("Retry details").performClick()
            compose.onNodeWithText(metadata).assertIsDisplayed()
            val expandedFailure = layout(item.note)
            assertFalse("Details show the complete failure: $expandedFailure", expandedFailure.hasVisualOverflow)
            assertEquals("Details include the end of the diagnostic", item.note.length, expandedFailure.getLineEnd(expandedFailure.lineCount - 1, visibleEnd = true))
            for (line in 0 until expandedFailure.lineCount) assertFalse("Details must not ellipsize line $line", expandedFailure.isLineEllipsized(line))
            compose.onNodeWithText("Becomes a comment on GitHub.").performScrollTo().assertIsDisplayed()
            val hint = compose.onNode(hasSetTextAction() and hasText("Hint for the next attempt (optional)"))
            hint.performTextReplacement("Please check the empty input case.")
            menu()
            compose.onNodeWithText("Hide details").performClick()
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            assertEquals(collapsedHeight, compose.onNodeWithTag("stopped-card").getUnclippedBoundsInRoot().height)
            menu()
            compose.onNodeWithText("Retry details").performClick()
            hint.assertTextContains("Please check the empty input case.")
            menu()
            compose.onNodeWithText("Copy task").assertIsEnabled()
            compose.onNodeWithText("Hide details").performClick()

            acting = true
            compose.onNode(hasText("Try again") and hasClickAction()).assertIsNotEnabled()
            compose.onNode(hasText("Dismiss") and hasClickAction()).assertIsNotEnabled()
            menu()
            compose.onNodeWithText("Copy task").assertIsNotEnabled()
            compose.onNodeWithText("Retry details").performClick()
            // A disabled field offers no way to set its text, so `hint` does not find it.
            compose.onNodeWithText("Hint for the next attempt (optional)").assertIsNotEnabled()
            menu()
            compose.onNodeWithText("Open on GitHub").assertIsEnabled().performClick()
            assertEquals(item.url, Shadows.shadowOf(app).nextStartedActivity.dataString)
            menu()
            compose.onNodeWithText("Pull request").performClick()
            assertEquals(item.pullUrl, Shadows.shadowOf(app).nextStartedActivity.dataString)
        }
    }

    @Test fun mergeReadyCardsKeepDetailsAndMergeConfirmation() = FakeBoard().use { fake ->
        val item = NightshiftBoard.parse(fake.state(), "").items[2]
        val model = NightshiftViewModel(app)
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme {
                WaitingCard(item, false, true, model) {}
            } } }
            compose.onNodeWithText("Merge").assert(SemanticsMatcher.expectValue(SuggestedKey, true))
            compose.onNodeWithText("Try again").assertIsEnabled().assert(SemanticsMatcher.expectValue(SuggestedKey, false))
            compose.onNodeWithText("Dismiss").assertIsEnabled()
            compose.onNodeWithContentDescription("Options for #3").performClick()
            compose.onNodeWithText("Details").performClick()
            compose.onNodeWithText("app · Issue #3 · 12 min").assertIsDisplayed()
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithText("Merge").performClick()
            compose.onNodeWithText("Merge #3?").assertIsDisplayed()
            assertTrue("Opening the confirmation must not merge", fake.requests.isEmpty())
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithText("Merge #3?").assertDoesNotExist()
            assertTrue("Cancelling must not merge", fake.requests.isEmpty())
        }
    }

    @Test fun stoppedCardsRetryWithAndWithoutAHint(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            board.cards.removeAt(0)
            board.cards.forEach { it.put("question", false).put("ready", false).put("note", "Tests failed.") }
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use {
                fun click(text: String) {
                    val button = hasText(text) and hasClickAction() and isEnabled()
                    compose.waitUntilAtLeastOneExists(button, 90_000)
                    compose.onAllNodes(button).onFirst().performSemanticsAction(SemanticsActions.OnClick)
                }
                click("Nightshift")
                val list = compose.onNode(hasScrollToIndexAction())
                compose.waitUntilAtLeastOneExists(hasText("Rename the button"), 90_000)
                list.performScrollToNode(hasText("Try again") and hasClickAction())
                click("Try again")
                compose.waitUntilAtLeastOneExists(hasText("#2 is queued."), 90_000)
                assertEquals(1, board.requests.size)
                list.performScrollToNode(hasContentDescription("Options for #3"))
                compose.onNodeWithContentDescription("Options for #3").performClick()
                click("Retry details")
                // The field is locked until the board has been loaded again after the first request.
                compose.waitUntilAtLeastOneExists(hasSetTextAction(), 90_000)
                list.performScrollToNode(hasSetTextAction())
                val hint = "Check \"empty\" input.\nKeep the existing API."
                compose.onNode(hasSetTextAction()).performTextReplacement(hint)
                compose.onNodeWithText("Becomes a comment on GitHub.").assertExists()
                list.performScrollToNode(hasText("Try again") and hasClickAction())
                click("Try again")
                compose.waitUntilAtLeastOneExists(hasText("#3 is queued."), 90_000)
                assertEquals(2, board.requests.size)
                board.requests.forEachIndexed { index, (path, body) ->
                    assertEquals("/api/queue", path)
                    assertEquals("me/app", body.getString("repo"))
                    assertEquals(index + 2, body.getInt("number"))
                    assertTrue(body.getBoolean("queued"))
                    assertFalse(body.has("next"))
                    assertEquals(if (index == 0) "" else hint, body.getString("answer"))
                }
            }
        }
    }

    @Test fun pendingUpdateIsCompactAndOnlyOfferedAfterTheRunEnds(): Unit = FakeBoard().use { fake ->
        val board = NightshiftBoard.parse(fake.state(), "").copy(active = true, version = "old")
        var state by androidx.compose.runtime.mutableStateOf(NightshiftState(board = board, version = "new"))
        var updates = 0
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme {
                Column { InstallNightshift(state) { updates++ } }
            } } }
            compose.onNodeWithText("Update available after this run").assertIsDisplayed()
            compose.onNodeWithText("Update Nightshift").assertDoesNotExist()
            compose.onAllNodes(hasClickAction()).assertCountEquals(0)
            assertEquals(0, updates)
            state = state.copy(board = board.copy(active = false), acting = true)
            compose.onNodeWithText("Update Nightshift").assertIsNotEnabled()
            state = state.copy(acting = false)
            compose.onNodeWithText("Update Nightshift").assertIsEnabled().performClick()
            assertEquals(1, updates)
            state = state.copy(board = board.copy(active = false, version = "new"))
            compose.onNodeWithText("Update Nightshift").assertDoesNotExist()
            compose.onNodeWithText("Update available after this run").assertDoesNotExist()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h891dp-night-420dpi")
    fun idleRunKeepsIssueTabsVisibleAndDetailsOneTapAway(): Unit = FakeBoard().use { fake ->
        val model = NightshiftViewModel(app)
        val board = NightshiftBoard.parse(fake.state(), "Last run output").copy(
            nightly = "23:00", ownerSteps = listOf(OwnerSteps("example/weather-app", 12, 14, listOf("Register the app", "Add the key"))),
            weeks = listOf(de.fgna.pocketdev.nightshift.Results("Week 52", 8, 5, 0.6, 3.2)),
        )
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme {
                androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) {
                    NightshiftScreen(model, NightshiftState(enabled = true, board = board), listOf("example/weather-app"), {})
                }
            } } }
            compose.onNodeWithText("Open 1").assertIsDisplayed()
            compose.onNodeWithText("Left for you in weather-app #14: 2 steps").assertIsDisplayed()
            compose.onNodeWithText("Last 24 h: 2 merged, 1 stopped").assertDoesNotExist()
            // Who works and when a run starts by itself is visible without a tap.
            for (text in listOf("Implements", "Reviews", "Start before capacity expires")) compose.onNodeWithText(text).assertIsDisplayed()
            compose.onNodeWithText("At the end of the week", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Limits: enough left").assertHasClickAction()
            compose.onNodeWithText("Run settings").performClick()
            for (text in listOf("Every night at 23:00", "Model settings", "Repositories (1)")) {
                compose.onNodeWithText(text).assertExists()
            }
            compose.onNodeWithText("Every night at 23:00").performClick()
            compose.onNodeWithText("Start every night").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithText("Run settings").performClick()
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("History and limits"))
            compose.onNodeWithText("History and limits").performClick()
            for (text in listOf("Last 24 h: 2 merged, 1 stopped", "Week 52", "5 of 8 merged · 0.6 corrections · about 3.2 % of the week", "Claude, 5 h · 60 % left")) {
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(text, substring = true))
                compose.onNode(hasText(text, substring = true)).assertIsDisplayed()
            }
            compose.onNodeWithText("Last run output").assertDoesNotExist()
            compose.onNodeWithText("Log of the last runs").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.onNodeWithText("Last run output").assertExists()
        }
    }

    @Test fun theLogLeavesOutSystemdUnlessARunEndedBadly() {
        val lines = listOf("Started nightshift.service - nightshift run.", "example/weather-app #1: Show rain", "  merged", "nightshift.service: Killing process 12 (java) with signal SIGKILL.", "nightshift.service: Consumed 6h CPU time.", "nightshift.service: Failed with result 'oom-kill'.")
        assertEquals(
            "example/weather-app #1: Show rain\n  merged\nnightshift.service: Failed with result 'oom-kill'.",
            NightshiftScripts.log(lines.joinToString("\n") { "POCKETDEV_NIGHTSHIFT_LOG:$it" }),
        )
    }

    @Test fun runSettingsTextAndArrowHaveDarkThemeContrast() = FakeBoard().use { fake ->
        val model = NightshiftViewModel(app)
        val board = NightshiftBoard.parse(fake.state(), "").copy(active = true)
        var background = Color.Unspecified
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme {
                background = androidx.compose.material3.MaterialTheme.colorScheme.background
                androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) {
                    NightshiftScreen(model, NightshiftState(board = board), emptyList(), {})
                }
            } } }
            fun contrast(color: Color): Float {
                val a = color.luminance()
                val b = background.luminance()
                return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
            }
            compose.waitForIdle()
            assertTrue("The fixture must use the dark theme", background.luminance() < 0.1f)
            for (expanded in listOf(false, true)) {
                val row = compose.onNodeWithText("Run settings").assertIsDisplayed()
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onNodeWithText("Run settings", useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                assertTrue("Run settings needs readable text", contrast(layouts.single().layoutInput.style.color) >= 4.5f)
                val bounds = row.fetchSemanticsNode().boundsInWindow
                scenario.onActivity { activity ->
                    val view = activity.window.decorView
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
                    val colors = (bounds.right.toInt() - 40 until bounds.right.toInt()).flatMap { x ->
                        (bounds.top.toInt() until bounds.bottom.toInt()).map { y -> Color(bitmap.getPixel(x, y)) }
                    }
                    assertTrue("The ${if (expanded) "collapse" else "expand"} arrow needs readable contrast", colors.count { contrast(it) >= 3f } >= 5)
                    bitmap.recycle()
                }
                row.performClick()
            }
        }
    }

    @Test fun quotaSummaryOpensAndClosesBothProvidersDuringActiveAndIdleRuns(): Unit = FakeBoard().use { fake ->
        fake.codexUsed = 86.0
        fake.readAt = System.currentTimeMillis() / 1000 - 7200
        val initial = NightshiftBoard.parse(fake.state(), "")
        var state by androidx.compose.runtime.mutableStateOf(NightshiftState(board = initial.copy(active = true)))
        val model = NightshiftViewModel(app)
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme {
                androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) {
                    NightshiftScreen(model, state, emptyList(), {})
                }
            } } }
            for (active in listOf(true, false)) {
                state = state.copy(board = initial.copy(active = active), acting = true)
                val summary = compose.onNodeWithText("Limits: Codex, week 14 % left")
                summary.performScrollTo().assertHasClickAction().assertIsEnabled().performClick()
                compose.onNodeWithText("Provider usage").assertIsDisplayed()
                for (text in listOf("Codex, week · 14 % left, resets ", "Claude, 5 h · 60 % left, resets ", "Claude, week · 29 % left", "Claude, as of ")) {
                    compose.onNode(hasText(text, substring = true)).performScrollTo().assertIsDisplayed()
                }
                compose.onNodeWithText("Close").performClick()
                compose.onNodeWithText("Provider usage").assertDoesNotExist()
                assertEquals(active, state.board!!.active)
                assertEquals(initial.runId, state.board!!.runId)
                assertTrue("Reading quotas must not send actions", fake.requests.isEmpty())
            }
            state = state.copy(board = initial.copy(agents = emptyList()))
            compose.onNodeWithText("Limits are not known yet").performScrollTo().performClick()
            compose.onNodeWithText("Codex · limits not known yet").assertIsDisplayed()
            compose.onNodeWithText("Claude · limits not known yet").assertIsDisplayed()
            compose.onNode(hasText("% left", substring = true)).assertDoesNotExist()
            compose.onNodeWithText("Close").performClick()
        }
    }

    @Test fun currentRunLogOpensWithoutChangingTheRunAndUpdatesWhileOpen() = FakeBoard().use { fake ->
        val initial = NightshiftBoard.parse(fake.state(), "Current run output").copy(active = true)
        var state by androidx.compose.runtime.mutableStateOf(NightshiftState(board = initial, acting = true))
        val model = NightshiftViewModel(app)
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme {
                androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) {
                    NightshiftScreen(model, state, emptyList(), {})
                }
            } } }
            compose.onNodeWithText("Current run log").performScrollTo().assertIsEnabled().performClick()
            compose.onNodeWithText("Current run output").assertIsDisplayed()
            state = state.copy(board = initial.copy(log = "New current run output"))
            compose.onNodeWithText("New current run output").assertIsDisplayed()
            state = state.copy(board = initial.copy(log = ""))
            compose.onNodeWithText("No log output available yet").assertIsDisplayed()
            compose.onNodeWithText("Close").performClick()
            compose.onNodeWithText("No log output available yet").assertDoesNotExist()
            assertTrue(state.board!!.active)
            assertEquals(initial.runId, state.board!!.runId)
            assertTrue("Reading logs must not send actions", fake.requests.isEmpty())
            state = state.copy(board = initial.copy(active = false))
            compose.onNodeWithText("Current run log").assertDoesNotExist()
        }
    }

    @Test fun activeRunNamesEveryIssueWithItsOwnStepAndOpensItsPullRequest(): Unit = FakeBoard().use { fake ->
        fake.active = true
        fake.cards.clear()
        fake.cards += card(7, "running", "Add forecasts").put("repo", "example/weather-app").put("step", "testing").put("pull_url", "https://github.com/example/weather-app/pull/17")
        fake.cards += card(8, "running", "Add search").put("repo", "example/notes").put("step", "writing")
        var state by androidx.compose.runtime.mutableStateOf(NightshiftState(enabled = true, board = NightshiftBoard.parse(fake.state(), "")))
        val model = NightshiftViewModel(app)
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme { androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) { NightshiftScreen(model, state, emptyList(), {}) } } } }
            compose.onNodeWithText("Working on 2 issues").assertIsDisplayed()
            compose.onNodeWithText("example/weather-app #7: Add forecasts").assertIsDisplayed().performClick()
            scenario.onActivity { assertEquals("https://github.com/example/weather-app/pull/17", Shadows.shadowOf(it).nextStartedActivity.dataString) }
            compose.onNodeWithText("Testing").assertIsDisplayed()
            compose.onNodeWithText("example/notes #8: Add search").assertIsDisplayed()
            compose.onNodeWithText("Writing the change").assertIsDisplayed()
            val board = state.board!!
            state = state.copy(board = board.copy(items = board.items.map { it.copy(step = if (it.number == 7) "merging" else "reviewing") }))
            compose.onNodeWithText("Merging").assertIsDisplayed()
            compose.onNodeWithText("Being reviewed").assertIsDisplayed()
            compose.onNodeWithText("me/app issue #1: testing").assertIsDisplayed()
            // #432: a Nightshift from before #418 names no step, so the app claims none and still shows what the run does.
            fake.cards.forEach { it.remove("step") }
            state = state.copy(board = NightshiftBoard.parse(fake.state(), ""))
            compose.onNodeWithText("example/notes #8: Add search").assertIsDisplayed()
            compose.onNodeWithText("Preparing the change").assertDoesNotExist()
            compose.onNodeWithText("me/app issue #1: testing").assertIsDisplayed()
            fake.cards.forEach { it.put("step", "") }
            state = state.copy(board = NightshiftBoard.parse(fake.state(), ""))
            compose.onAllNodes(hasText("Preparing the change")).assertCountEquals(2)
        }
    }

    @Test fun scarceLimitStaysOnTheCardAndShortageReplacesTheScheduledStart(): Unit = FakeBoard().use { fake ->
        fake.cards.clear()
        fake.cards += card(1, "queued", "Add forecasts")
        fake.codexUsed = 86.0
        fake.roles = JSONObject().put("implementer", "claude").put("reviewer", "codex")
        fake.spare = JSONObject().put("on", true).put("note", "Pauses until {at}.").put("at", fake.monday)
        var state by androidx.compose.runtime.mutableStateOf(NightshiftState(enabled = true, board = NightshiftBoard.parse(fake.state(), "")))
        val model = NightshiftViewModel(app)
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme { androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) { NightshiftScreen(model, state, emptyList(), {}) } } } }
            compose.onNodeWithText("Limits: Codex, week 14 % left").assertIsDisplayed()
            fake.codexUsed = 100.0
            state = state.copy(board = NightshiftBoard.parse(fake.state(), "Started nightshift.service\ncodex: Login missing or expired"))
            compose.onAllNodes(hasText("no capacity left", substring = true)).assertCountEquals(1)
            compose.onNode(hasText("no capacity left until", substring = true)).assertIsDisplayed()
            compose.onNode(hasText("Pauses until", substring = true)).assertDoesNotExist()
            compose.onNode(hasText("login of Codex", substring = true)).assertDoesNotExist()
            compose.onNodeWithText("Limits: Codex, week 0 % left").assertHasClickAction()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h2400dp-night-420dpi")
    fun runComesBeforeBoardItemsAndNeedsYouComesLast() = FakeBoard().use { fake ->
        val model = NightshiftViewModel(app)
        fake.active = true
        var state by androidx.compose.runtime.mutableStateOf(NightshiftState(enabled = true, board = NightshiftBoard.parse(fake.state(), "")))
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme { androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) { NightshiftScreen(model, state, emptyList(), {}) } } } }
            fun assertOrder(vararg labels: String) {
                val bounds = labels.map { compose.onNodeWithText(it).assertIsDisplayed().fetchSemanticsNode().boundsInRoot }
                labels.toList().zipWithNext().forEachIndexed { index, (before, after) ->
                    assertTrue("$before must appear above $after", bounds[index].bottom <= bounds[index + 1].top)
                }
            }
            assertOrder("Run", "A run is active", "me/app issue #1: testing", "Open 1", "Add a dark theme", "Needs you", "Rename the button", "Update the parser")
            compose.onNodeWithText("Stop run").assertIsEnabled()
            fake.active = false
            state = state.copy(board = NightshiftBoard.parse(fake.state(), ""))
            assertOrder("Run", "No run is active", "Nothing is queued", "Open 1", "Add a dark theme", "Needs you", "Rename the button", "Update the parser")
        }
    }

    @Test fun nightshiftIsShownOnRequestAndControlled(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
                fun picture(name: String) = picture(scenario, name)
                fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, 90_000)
                fun waitFor(text: String) = waitFor(hasText(text, substring = true))
                fun click(text: String) {
                    val button = hasText(text) and hasClickAction() and isEnabled()
                    waitFor(button)
                    compose.onAllNodes(button).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                fun sent(count: Int) = runCatching { compose.waitUntil(90_000) { compose.onAllNodes(isRoot()).fetchSemanticsNodes(); board.requests.size == count } }.onFailure { picture("n-failed") }.getOrThrow()

                waitFor("Workspace")
                compose.onNode(hasText("Nightshift")).assertDoesNotExist()
                click("More"); click("Nightshift")
                compose.onNode(hasText("Show Nightshift at the top")).performClick()
                click("Nightshift")

                // The run comes first; owner actions are below the operational board.
                waitFor("No run is active")
                val list = compose.onNode(hasScrollToIndexAction())
                list.performScrollToNode(hasText("History and limits"))
                click("History and limits")
                waitFor("Last 24 h: 2 merged, 1 stopped")
                waitFor("Claude, 5 h · 60 % left")
                click("History and limits")
                list.performScrollToIndex(0)
                list.performScrollToNode(hasText("Merge") and hasClickAction())
                compose.onNode(hasText("Merge") and hasClickAction()).assert(SemanticsMatcher.expectValue(SuggestedKey, true))
                list.performScrollToNode(hasText("Start now"))
                compose.onNode(hasText("Start now")).assert(SemanticsMatcher.expectValue(SuggestedKey, false))
                list.performScrollToNode(hasText("Answer") and hasClickAction())
                compose.onNode(hasText("Your answer") and hasSetTextAction()).assertDoesNotExist()
                click("Answer")
                compose.onNode(hasText("Answer") and hasClickAction()).assertIsNotEnabled()
                list.performScrollToNode(hasText("Your answer") and hasSetTextAction())
                picture("n1")
                val answer = "It's \"Save\" \\ 100 %s @me\n\$(touch pwned)"
                compose.onNode(hasSetTextAction() and hasText("Your answer")).performTextReplacement(answer)
                // The reply that is being written is the next step now.
                waitFor(hasText("Answer") and SemanticsMatcher.expectValue(SuggestedKey, true))
                compose.onAllNodes(SemanticsMatcher.expectValue(SuggestedKey, true)).assertCountEquals(1)
                click("Answer"); sent(1)
                assertEquals("/api/queue", board.requests[0].first)
                assertEquals(answer, board.requests[0].second.getString("answer"))
                list.performScrollToIndex(0)
                waitFor("#2 is queued.")

                list.performScrollToNode(hasText("Merge") and hasClickAction())
                click("Merge")
                waitFor("Merge #3?")
                assertEquals("Merging needs a confirmation", 1, board.requests.size)
                click("Merge"); sent(2)
                list.performScrollToIndex(0)
                waitFor("#3 is merged.")

                click("Automatic ▾"); click("Codex"); sent(3)
                assertEquals("codex", board.requests[2].second.getString("reviewer"))
                waitFor("Codex ▾")
                // Queued work waits for a start.
                waitFor(hasText("Start now") and isEnabled() and SemanticsMatcher.expectValue(SuggestedKey, true))
                click("Automatic ▾"); click("Codex"); sent(4)
                waitFor("To review its own work, claude needs a review_model.")

                // What does not need the owner is one line with a menu.
                picture("n4")
                list.performScrollToNode(hasContentDescription("Move #2 up"))
                compose.onNodeWithContentDescription("Move #2 up").performScrollTo().assertIsNotEnabled()
                compose.onNodeWithContentDescription("Move #2 down").assertIsNotEnabled()
                compose.onNodeWithContentDescription("Options for #2").performClick()
                waitFor("Remove from the queue"); click("Open on GitHub")
                list.performScrollToIndex(0)

                // The models are the next step while they are in the way.
                waitFor(hasText("Start now") and isEnabled() and SemanticsMatcher.expectValue(SuggestedKey, false))
                click("Start now"); sent(5)
                waitFor("me/app issue #1: testing")
                assertEquals("Following a run is no command of the user", 0, SshjCommandExecutor.activeUserCommandCount())
                picture("n2")
                click("Stop run"); sent(6)
                assertFalse(board.requests[5].second.getBoolean("start"))
                waitFor("No run is active")

                // The models are chosen in the settings, and the refusal above leads there.
                click("Automatic ▾"); click("Codex"); sent(7)
                click("Choose models")
                waitFor("Reviews its own work with")
                click("Default ▾"); click("Opus"); sent(8)
                click("Never ▾"); click("Sonnet"); sent(9)
                waitFor("Sonnet ▾")
                picture("n3")
                assertEquals("""{"agent":"claude","model":"opus","review_model":"sonnet","models":{}}""", board.requests[8].second.toString())
                click("Opus ▾"); click("Other…")
                compose.onNode(hasSetTextAction()).performTextReplacement("claude-x")
                click("Save"); sent(10)
                waitFor("claude-x ▾")

                // One tap chooses a model for each effort, without the one that reviews.
                click("Use Haiku, Opus"); sent(11)
                assertEquals("""{"instant":"haiku","high":"opus"}""", board.requests[10].second.getJSONObject("models").toString())
                waitFor("Same as high ▾")
                picture("n5")
                click("Haiku ▾")
                waitFor(hasText("Sonnet") and hasClickAction()) // #406: the model that reviews may also write
                click("None"); sent(12)
                assertEquals("""{"high":"opus"}""", board.requests[11].second.getJSONObject("models").toString())
                click("Nightshift")
                waitFor("No run is active")

                board.close()
                click("Refresh")
                waitFor("The Nightshift board does not answer.")
                waitFor("The values below are older.")
            }
        }
    }

    @Test fun aRunWithoutCapacityIsExplainedAndAnotherAgentOffered(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
            board.cards.clear()
            board.cards += card(1, "queued", "Add a dark theme")
            board.roles = JSONObject().put("implementer", "claude").put("reviewer", "codex")
            board.codexUsed = 100.0
            board.endsAtOnce = true
            ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
                fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, 90_000)
                fun click(text: String) {
                    val button = hasText(text) and hasClickAction() and isEnabled()
                    waitFor(button)
                    compose.onAllNodes(button).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                fun suggested(value: Boolean) = isEnabled() and SemanticsMatcher.expectValue(SuggestedKey, value)
                click("Nightshift")
                waitFor(hasText("Codex has no capacity left until", substring = true) and hasText("needs it to review", substring = true))
                waitFor(hasText("Start now") and suggested(false))
                waitFor(hasText("Choose a model for reviews by Claude") and suggested(true))
                // It can still be started, but the page does not claim that it is starting for ever.
                click("Start now")
                compose.waitUntil(90_000) { compose.onAllNodes(isRoot()).fetchSemanticsNodes(); board.requests.size == 1 }
                waitFor(hasText("Start now") and isEnabled())
                compose.onNode(hasText("The run is starting.")).assertDoesNotExist()
                System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
                    scenario.onActivity { activity ->
                        val view = activity.window.decorView
                        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
                        File(folder, "shortage.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                }
                click("Choose a model for reviews by Claude")
                click("Default ▾"); click("Opus")
                click("Never ▾"); click("Sonnet")
                waitFor(hasText("Sonnet ▾"))
                click("Nightshift"); click("Let Claude review")
                waitFor(hasText("Start now") and suggested(true))
                assertEquals("""{"implementer":"claude","reviewer":"claude"}""", board.requests.last().second.toString())
                compose.onNode(hasText("no capacity left", substring = true)).assertDoesNotExist()
            }
        }
    }

    /** #342 */
    @Test fun theReasonWhyARunEndedIsKnown() = FakeBoard().use { fake ->
        fun board() = NightshiftBoard.parse(fake.state(), "Started nightshift.service - x\n  Not available now: codex.")
        fake.ended = "Stopped, or the server shut down."
        assertEquals("Stopped, or the server shut down.", board().whyEnded)
        assertTrue(board().endInWords, "Stopped, or the server shut down · " in board().endInWords)
        fake.active = true
        assertEquals(null, board().whyEnded)
    }

    @Test fun onlyAFreeAgentWithoutExtraCostIsOffered() {
        val now = 1_000_000L
        fun agent(id: String, used: Float = 0f, resets: Long? = now + 1, max: Double? = null) =
            Agent(id, listOf(QuotaWindow("5 h", 0f, now + 9), QuotaWindow("week", used, resets)), 0.0, max)
        fun board(implementer: String, reviewer: String, vararg agents: Agent, log: String = "") = NightshiftBoard(
            emptyList(), emptyList(), emptyList(), agents.toList(), implementer, reviewer, "", false, "", 0, 0, log)
        val full = agent("codex", 100f)
        assertEquals(null, board("claude", "codex", agent("claude"), agent("codex", 95f)).shortage(now))
        assertEquals("a limit that was reset", null, board("claude", "codex", agent("claude"), agent("codex", 100f, now)).shortage(now))
        assertEquals("the choice of Nightshift", null, board("claude", "auto", agent("claude"), full).shortage(now))
        assertEquals(now + 1, board("claude", "codex", agent("claude"), full).shortage(now)!!.untilMs)
        assertEquals(null, board("claude", "codex", agent("claude"), agent("codex", 100f, null)).shortage(now)!!.untilMs)
        assertEquals(null, board("claude", "codex", agent("claude", 100f), full, agent("openrouter", max = 5.0)).shortage(now)!!.substitute)
        assertEquals("needs no second model", Substitute(agent("local"), false), board("claude", "codex", agent("claude"), full, agent("local")).shortage(now)!!.substitute)
        board("codex", "claude", agent("claude"), full, agent("local")).shortage(now)!!.let { assertFalse(it.reviews); assertEquals("local", it.substitute!!.agent.id) }

        val short = "Started nightshift.service - x\nme/app issue #1: x\n  No capacity left for codex.\nRun ended, 1 item(s) stay queued."
        assertEquals("No capacity left for codex.", board("auto", "auto", log = short).whyEnded)
        assertEquals("an earlier run", null, board("auto", "auto", log = "$short\nStarted nightshift.service - x\nQueue empty.").whyEnded)
        val codexOut = "Started nightshift.service - x\n  codex: Login missing or expired. 401 Unauthorized\n  Not available now: codex."
        assertEquals("codex", board("auto", "auto", agent("claude"), full, log = codexOut).loggedOut?.id)
        assertEquals("Not available now: codex.", board("auto", "auto", log = codexOut).whyEnded)
        assertEquals("before the login", null, board("auto", "auto", full, log = "$codexOut\nStarted nightshift.service - x\n  codex is working").loggedOut)
        // The words of Claude itself, from a Nightshift that does not recognize them.
        val claudeOut = "  claude is working\n  stopped: claude failed: Failed to authenticate: OAuth session expired and could not be refreshed\nFinished. Nothing else is queued."
        assertEquals("claude", board("claude", "claude", agent("claude"), full, log = claudeOut).loggedOut?.id)
    }

    @Test fun oneLineNamesTheAgentsAndOnlyLowLimits() {
        fun agent(id: String, vararg used: Float) = Agent(id, used.map { QuotaWindow("5 h", it, null) }, 0.0, null)
        fun board(implementer: String, reviewer: String, vararg agents: Agent) = NightshiftBoard(
            emptyList(), emptyList(), emptyList(), agents.toList(), implementer, reviewer, "", false, "", 0, 0, "")
        assertEquals("Limits are not known yet", board("auto", "auto", agent("claude")).limitsInWords)
        assertEquals("Limits: enough left", board("auto", "auto", agent("claude", 80f)).limitsInWords)
        assertEquals("Limits: Claude, 5 h 14 %, Codex, 5 h 0 % left", board("auto", "auto", agent("claude", 86f), agent("codex", 100f, 3f)).limitsInWords)
    }

    @Test fun spareCapacityOpensTheQueueOncePerWindow(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            NightshiftWatch.preferences(app).edit().putBoolean("enabled", true).putBoolean("notify", true).commit()
            val notices = Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
            val reset = System.currentTimeMillis() / 1000 + 86400
            board.cards.clear()
            for (i in 1..16) board.cards += card(i, "open", "Small task $i")
            board.spare = JSONObject().put("on", true).put("prompt", "codex").put("at", reset)
                .put("note", "Codex has 94% of its week left. Resets {at}.")
            fun seen() = NightshiftWatch.seen(app, NightshiftBoard.parse(board.state(), ""), false)
            seen()
            val shown = notices.getNotification(NightshiftWatch.CAPACITY)
            assertEquals("Queue issues: 16 ready", shown.extras.getString(android.app.Notification.EXTRA_TITLE))
            val intent = Shadows.shadowOf(shown.contentIntent).savedIntent
            assertTrue(intent.getBooleanExtra(NightshiftWatch.EXTRA_QUEUE, false))
            NightshiftWatch.dismiss(app)
            seen()
            assertEquals(0, notices.size())
            board.spare!!.put("at", reset + 604800)
            seen()
            assertEquals(1, notices.size())
            board.spare!!.remove("prompt")
            seen()
            assertEquals(0, notices.size())
            ActivityScenario.launch<InteractiveMainActivity>(intent).use {
                compose.waitUntilAtLeastOneExists(hasText("Select all"), 90_000)
                compose.onNode(hasText("Queue") and hasClickAction()).assertIsNotEnabled()
                assertTrue(board.requests.isEmpty())
            }
        }
    }

    /** #295: Android looks from time to time, also while PocketDev is closed. */
    @Test fun aNotificationSaysOnceThatARunHasEnded(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val main = Shadows.shadowOf(android.os.Looper.getMainLooper())
            fun await(what: String, condition: () -> Boolean) {
                val end = System.nanoTime() + 90_000_000_000
                while (!condition()) {
                    assertTrue("$what timed out", System.nanoTime() < end)
                    main.idleFor(20, java.util.concurrent.TimeUnit.MILLISECONDS)
                    Thread.sleep(5)
                }
            }
            val jobs = app.getSystemService(android.app.job.JobScheduler::class.java)
            val notifications = Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java))
            fun watched() = jobs.getPendingJob(NightshiftWatch.JOB) != null
            fun look() {
                val service = org.robolectric.Robolectric.buildService(NightshiftWatchService::class.java).create().get()
                val looks = service.onStartJob(org.robolectric.shadow.api.Shadow.newInstanceOf(android.app.job.JobParameters::class.java))
                if (looks) await("a look") { Shadows.shadowOf(service).isJobFinished }
            }
            val nightshift = NightshiftViewModel(app)
            fun refresh() {
                await("an earlier answer") { !nightshift.state.value.loading }
                nightshift.refresh()
                await("the board") { nightshift.state.value.let { it.board != null && !it.loading } }
            }
            nightshift.setEnabled(true)
            refresh()
            assertFalse("nothing can end", watched())

            board.active = true
            refresh()
            assertTrue(watched())
            look()
            assertEquals("still running", 0, notifications.size())
            board.active = false
            install(sshd, "exit 1")
            look()
            assertEquals("a failed look says nothing", 0 to true, notifications.size() to watched())
            install(sshd, "echo '${board.url}'")
            look()
            val shown = notifications.getNotification(NightshiftWatch.NOTIFICATION)
            assertEquals("Nightshift has finished", shown.extras.getString(android.app.Notification.EXTRA_TITLE))
            assertEquals("${board.cards.count { it.getString("column") == "stopped" }} items need you · Last 24 h: 2 merged, 1 stopped", shown.extras.getString(android.app.Notification.EXTRA_TEXT))
            assertTrue(Shadows.shadowOf(shown.contentIntent).savedIntent.hasExtra(NightshiftWatch.EXTRA_OPEN))
            assertFalse(watched())
            NightshiftWatch.dismiss(app)
            look()
            assertEquals("once for each run", 0, notifications.size())

            // The owner sees it on the page, or does not want to be told.
            board.active = true
            refresh()
            NightshiftScreenState.visible = true
            board.active = false
            refresh()
            NightshiftScreenState.visible = false
            board.active = true
            refresh()
            nightshift.setNotify(false)
            assertFalse(watched())
            board.active = false
            look()
            assertEquals(0, notifications.size())

            // A run that starts by itself is noticed without opening PocketDev.
            board.nightly = "23:00"
            nightshift.setNotify(true)
            refresh()
            assertTrue(watched())
            for (active in listOf(true, false)) { board.active = active; look() }
            assertEquals(1 to true, notifications.size() to watched())
            NightshiftWatch.dismiss(app)

            // A tap leads to the page.
            ActivityScenario.launch<InteractiveMainActivity>(Shadows.shadowOf(shown.contentIntent).savedIntent).use {
                compose.waitUntilAtLeastOneExists(hasText("No run is active"), 90_000)
            }
        }
    }

    @Test fun queueArrowsMoveOneGlobalPositionAndKeepAccessibleBoundaries(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            board.cards.clear()
            board.cards += card(1, "queued", "First task")
            board.cards += card(2, "queued", "Hidden task").put("repo", "example/other")
            board.cards += card(3, "queued", "Last task")
            board.repositories.writeText("me/app\nexample/other\n")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use {
                fun click(text: String) {
                    compose.waitUntilAtLeastOneExists(hasText(text) and hasClickAction(), 90_000)
                    compose.onNode(hasText(text) and hasClickAction()).performClick()
                }
                click("Nightshift")
                compose.waitUntilAtLeastOneExists(hasContentDescription("Move #1 up"), 90_000)
                val list = compose.onNode(hasScrollToIndexAction())
                fun arrow(number: Int, direction: String): SemanticsNodeInteraction {
                    val target = hasContentDescription("Move #$number $direction")
                    list.performScrollToNode(target)
                    return compose.onNode(target).performScrollTo()
                }
                arrow(1, "up").assertIsNotEnabled()
                arrow(3, "down").assertIsNotEnabled().assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).assertWidthIsAtLeast(androidx.compose.ui.unit.Dp(48f))
                arrow(3, "up").assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).assertWidthIsAtLeast(androidx.compose.ui.unit.Dp(48f))
                // Filtering does not supply a shorter order to the API.
                list.performScrollToIndex(0)
                click("All repositories ▾"); click("app")
                compose.onAllNodes(hasText("Hidden task")).assertCountEquals(0)
                arrow(3, "up").performClick()
                // Waiting for the message keeps the app going, waiting for the request alone does not.
                compose.waitUntilAtLeastOneExists(hasText("#3 moved up."), 90_000)
                compose.waitUntilAtLeastOneExists(hasContentDescription("Move #3 down") and isEnabled(), 90_000)
                val request = board.requests.single()
                assertEquals("/api/move", request.first)
                assertEquals(3, request.second.getInt("number"))
                assertEquals(-1, request.second.getInt("direction"))
                assertEquals("me/app#1, example/other#2, me/app#3", request.second.getString("revision"))
                assertEquals(listOf(1, 3, 2), NightshiftBoard.parse(board.state(), "").items.map { it.number })
                arrow(3, "down").assertIsEnabled().performClick()
                compose.waitUntilAtLeastOneExists(hasText("#3 moved down."), 90_000)
                compose.waitUntilAtLeastOneExists(hasContentDescription("Move #3 up") and isEnabled(), 90_000)
                arrow(3, "down").assertIsNotEnabled()
                assertEquals(2, board.requests.size)
                assertEquals(listOf(1, 2, 3), NightshiftBoard.parse(board.state(), "").items.map { it.number })
            }
        }
    }

    @Test fun openSortUsesGithubTimestampsAcrossRepositoriesAndCombinesWithFiltering() {
        fun issue(repo: String, number: Int, created: String?, updated: String?) = card(number, "open", "Task")
            .put("repo", repo).put("created", created ?: JSONObject.NULL).put("updated", updated ?: JSONObject.NULL)
        val cards = JSONArray()
            .put(issue("example/zebra", 2, "2026-12-03T00:00:00Z", "2026-12-03T00:00:00Z"))
            .put(issue("example/alpha", 900, "2026-12-01T00:00:00Z", "2026-12-09T00:00:00Z"))
            .put(issue("example/alpha", 4, "2026-12-02T00:00:00Z", "2026-12-02T00:00:00Z"))
            .put(issue("example/alpha", 3, "2026-12-02T01:00:00+01:00", "2026-12-02T00:00:00Z"))
            .put(issue("example/zebra", 1, null, null))
            .put(issue("example/alpha", 1, "invalid", ""))
            .put(issue("example/alpha", 5, null, "2026-12-10T00:00:00Z"))
            .put(card(99, "open", "Acceptance: for the owner").put("gap", "for you, not for an agent"))
            .put(card(8, "queued", "First queued").put("queue_position", 0))
            .put(card(7, "queued", "Second queued").put("queue_position", 1))
            .put(card(6, "running", "Running"))
            .put(card(5, "merged", "Merged"))
            .put(card(4, "stopped", "Stopped"))
        val json = JSONObject().put("cards", cards).put("run", JSONObject().put("active", true))
        val board = NightshiftBoard.parse(json, "")
        fun order(sort: OpenSort = OpenSort.NEWEST, repo: String? = null) = board.openIssues(repo, sort).map { "${it.repository}#${it.number}" }
        val newest = listOf("example/zebra#2", "example/alpha#3", "example/alpha#4", "example/alpha#900", "example/alpha#1", "example/alpha#5", "example/zebra#1")
        assertEquals(newest, order())
        assertEquals(listOf("example/alpha#900", "example/alpha#3", "example/alpha#4", "example/zebra#2", "example/alpha#1", "example/alpha#5", "example/zebra#1"), order(OpenSort.OLDEST))
        assertEquals(listOf("example/alpha#5", "example/alpha#900", "example/zebra#2", "example/alpha#3", "example/alpha#4", "example/alpha#1", "example/zebra#1"), order(OpenSort.UPDATED))
        assertEquals(listOf("example/alpha#3", "example/alpha#4", "example/alpha#900", "example/alpha#1", "example/alpha#5", "example/zebra#2", "example/zebra#1"), order(OpenSort.REPOSITORY))
        for (sort in OpenSort.entries) {
            assertEquals(order(sort).filter { it.startsWith("example/alpha#") }, order(sort, "example/alpha"))
            assertTrue(order(sort, "example/absent").isEmpty())
        }
        assertEquals(newest, board.copy(items = board.items.reversed()).openIssues().map { "${it.repository}#${it.number}" })
        assertEquals(listOf(8, 7), board.listed.filter { it.column == Column.QUEUED }.map { it.number })
        assertEquals(listOf(2, 900, 4, 3, 1, 1, 5, 99), board.candidates.map { it.number })
        assertEquals(listOf(6), board.running.map { it.number })
        assertEquals(cards.length(), board.items.size)
        // Refresh while a run is active: a newly discovered issue goes straight to its chronological position.
        cards.put(issue("example/alpha", 2, "2026-12-04T00:00:00Z", "2026-12-04T00:00:00Z"))
        val refreshed = NightshiftBoard.parse(json, "")
        assertEquals(listOf("example/alpha#2") + newest, refreshed.openIssues().map { "${it.repository}#${it.number}" })
        assertEquals(board.items, refreshed.items.dropLast(1))
    }

    @Test fun openSortControlIsLocalAndKeepsItsChoiceAfterReopening(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            board.cards.clear()
            board.cards += card(1, "open", "New issue").put("created", "2026-12-03T00:00:00Z")
            board.cards += card(9, "queued", "Waiting task")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            NightshiftWatch.preferences(app).edit().putBoolean("enabled", true).commit()
            fun click(text: String) {
                val button = hasText(text) and hasClickAction()
                compose.waitUntilAtLeastOneExists(button, 90_000)
                compose.onNode(button).performClick()
            }
            ActivityScenario.launch(InteractiveMainActivity::class.java).use {
                click("Nightshift")
                compose.waitUntilAtLeastOneExists(hasText("Queued 1"), 90_000)
                compose.onNodeWithText("Newest first ▾").assertDoesNotExist()
                click("Open 1")
                for ((before, after) in listOf("Newest first" to "Oldest first", "Oldest first" to "Recently updated", "Recently updated" to "By repository")) {
                    click("$before ▾"); click(after)
                    compose.onNodeWithText("$after ▾").assertExists()
                }
                click("All repositories ▾"); click("app")
                compose.onNodeWithText("By repository ▾").assertExists()
                click("Queued 1")
                compose.onNodeWithText("By repository ▾").assertDoesNotExist()
            }
            ActivityScenario.launch(InteractiveMainActivity::class.java).use {
                click("Nightshift")
                compose.waitUntilAtLeastOneExists(hasText("Queued 1"), 90_000)
                click("Open 1")
                compose.onNodeWithText("By repository ▾").assertExists()
                assertTrue(board.requests.isEmpty())
                assertEquals(listOf("open", "queued"), board.cards.map { it.getString("column") })
            }
        }
    }

    @Test fun openSortPreferenceDefaultsToNewestAndSurvivesNewViewModels() {
        val prefs = NightshiftWatch.preferences(app)
        val model = NightshiftViewModel(app)
        assertEquals(OpenSort.NEWEST, model.state.value.openSort)
        assertFalse(prefs.contains("open-sort"))
        for (sort in OpenSort.entries) {
            model.setOpenSort(sort)
            assertEquals(sort, model.state.value.openSort)
            assertEquals(sort, NightshiftViewModel(app).state.value.openSort)
            assertFalse(model.state.value.acting || model.state.value.loading)
        }
        model.setServer("another-server")
        assertEquals(OpenSort.REPOSITORY, model.state.value.openSort)
        prefs.edit().putString("open-sort", "unknown").commit()
        assertEquals(OpenSort.NEWEST, NightshiftViewModel(app).state.value.openSort)
    }

    @Test fun queuePositionsAndRevisionSurviveParsingWithoutFiltering() {
        val json = JSONObject().put("queue_revision", "saved-order")
            .put("run", JSONObject().put("active", true).put("id", "current-run").put("stop_after_pr", true))
            .put("cards", JSONArray()
            .put(card(8, "queued", "First").put("repo", "example/other").put("queue_position", 0))
            .put(card(3, "queued", "Second").put("queue_position", 1))
            .put(card(1, "running", "Already running").put("queue_position", JSONObject.NULL)))
        val parsed = NightshiftBoard.parse(json, "")
        assertEquals("saved-order", parsed.queueRevision)
        assertEquals("current-run", parsed.runId)
        assertTrue(parsed.active && parsed.stopAfterPr)
        assertEquals(listOf(0, 1, null), parsed.items.map { it.queuePosition })
        assertEquals(1, parsed.listed.single { it.repository == "me/app" && it.column == de.fgna.pocketdev.nightshift.Column.QUEUED }.queuePosition)
    }

    @Test fun dismissKeepsOtherStoppedCardsAndShowsErrors(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            board.refused = 2
            ActivityScenario.launch(InteractiveMainActivity::class.java).use {
                fun click(text: String) {
                    val button = hasText(text) and hasClickAction() and isEnabled()
                    compose.waitUntilAtLeastOneExists(button, 90_000)
                    compose.onAllNodes(button).onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                click("More"); click("Nightshift")
                compose.onNode(hasText("Show Nightshift at the top")).performClick()
                click("Nightshift")
                compose.waitUntilAtLeastOneExists(hasText("No run is active"), 90_000)
                val list = compose.onNode(hasScrollToIndexAction())
                list.performScrollToNode(hasText("Rename the button"))
                click("Dismiss")
                compose.waitUntilAtLeastOneExists(hasText("Dismiss failed."), 90_000)
                // The list is still at the card.
                compose.onNode(hasText("Dismiss failed.")).assertIsDisplayed()
                compose.onNode(hasText("Rename the button")).assertIsDisplayed()
                assertEquals("/api/dismiss", board.requests.single().first)
                assertEquals(2, board.requests.single().second.getInt("number"))
                list.performScrollToNode(hasText("Rename the button"))
                compose.onNode(hasText("Rename the button")).assertExists()
                board.refused = 0
                click("Dismiss")
                compose.waitUntilAtLeastOneExists(hasText("#2 is dismissed."), 90_000)
                compose.onNode(hasText("#2 is dismissed.")).assertIsDisplayed()
                list.performScrollToNode(hasText("Update the parser"))
                compose.waitUntilAtLeastOneExists(hasText("Update the parser"), 90_000)
                compose.waitUntilDoesNotExist(hasText("Which \"name\" should it have?"), 90_000)
                assertEquals("open", board.cards.first { it.getInt("number") == 2 }.getString("column"))
                assertEquals("stopped", board.cards.first { it.getInt("number") == 3 }.getString("column"))
            }
        }
    }

    @Test fun dismissAllConfirmsTheWholeWaitingQueueAndSurvivesReopening(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            board.cards.clear()
            board.cards += card(1, "queued", "First waiting task")
            board.cards += card(2, "queued", "Other repository task").put("repo", "example/other")
            board.cards += card(3, "running", "Active task")
            board.cards += card(4, "stopped", "Needs a decision")
            board.cards += card(5, "open", "Unqueued task")
            board.repositories.writeText("me/app\nexample/other\n")
            board.active = true
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            NightshiftWatch.preferences(app).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use {
                fun click(text: String) {
                    val button = hasText(text) and hasClickAction() and isEnabled()
                    compose.waitUntilAtLeastOneExists(button, 90_000)
                    compose.onNode(button).performClick()
                }
                click("Nightshift"); click("Queued 2")
                // Even with a repository filter, the confirmation explicitly covers the whole queue.
                click("All repositories ▾"); click("app")
                click("Dismiss all")
                compose.onNodeWithText("Dismiss 2 queued entries?").assertIsDisplayed()
                compose.onNode(hasText("across all repositories", substring = true)).assertIsDisplayed()
                click("Cancel")
                assertTrue(board.requests.isEmpty())
                click("Dismiss all")
                compose.onNode(hasText("Dismiss all") and hasAnyAncestor(isDialog())).performClick()
                compose.waitUntilAtLeastOneExists(hasText("2 entries are dismissed."), 90_000)
                assertEquals(listOf(1, 2), board.requests.map { it.second.getInt("number") })
                assertTrue(board.requests.all { it.first == "/api/queue" && !it.second.getBoolean("queued") })
                assertEquals(listOf("open", "open", "running", "stopped", "open"), board.cards.map { it.getString("column") })
                assertTrue(board.active)
                click("Refresh")
                compose.waitUntilAtLeastOneExists(hasText("Nothing is queued. Queue items from Open."), 90_000)
                compose.onNode(hasText("Dismiss all") and hasClickAction()).assertDoesNotExist()
            }
            ActivityScenario.launch(InteractiveMainActivity::class.java).use {
                val nightshift = hasText("Nightshift") and hasClickAction()
                compose.waitUntilAtLeastOneExists(nightshift, 90_000)
                compose.onNode(nightshift).performClick()
                compose.waitUntilAtLeastOneExists(hasText("Queued 0"), 90_000)
                assertEquals(2, board.requests.size)
            }
        }
    }

    @Test fun dismissAllRetainsFailuresAndOffersRetry(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            board.cards.clear()
            for (number in 1..3) board.cards += card(number, "queued", "Waiting task $number")
            board.refused = 2
            board.removing = java.util.concurrent.CountDownLatch(1)
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            NightshiftWatch.preferences(app).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use {
                fun click(text: String) {
                    val button = hasText(text) and hasClickAction() and isEnabled()
                    compose.waitUntilAtLeastOneExists(button, 90_000)
                    compose.onNode(button).performClick()
                }
                click("Nightshift"); click("Dismiss all")
                compose.onNode(hasText("Dismiss all") and hasAnyAncestor(isDialog())).performClick()
                compose.waitUntilAtLeastOneExists(hasText("Dismissing 1 of 3…"), 90_000)
                compose.onNode(hasText("Dismiss all") and hasClickAction()).assertIsNotEnabled()
                board.removing?.countDown()
                compose.waitUntilAtLeastOneExists(hasText("2 of 3 entries are dismissed.\nme/app #2: This item is closed.\nRefresh the board, then retry the remaining entries."), 90_000)
                compose.waitUntilAtLeastOneExists(hasText("Queued 1"), 90_000)
                compose.onNodeWithText("Waiting task 2").assertExists()
                compose.onNodeWithText("Waiting task 1").assertDoesNotExist()
                compose.onNodeWithText("Waiting task 3").assertDoesNotExist()
                assertEquals(listOf(1, 2, 3), board.requests.map { it.second.getInt("number") })
                board.refused = 0
                click("Dismiss all")
                compose.onNodeWithText("Dismiss 1 queued entry?").assertIsDisplayed()
                compose.onNode(hasText("Dismiss all") and hasAnyAncestor(isDialog())).performClick()
                compose.waitUntilAtLeastOneExists(hasText("1 entry is dismissed."), 90_000)
                assertEquals(listOf(1, 2, 3, 2), board.requests.map { it.second.getInt("number") })
                compose.waitUntilAtLeastOneExists(hasText("Queued 0"), 90_000)
                compose.onNode(hasText("Dismiss all") and hasClickAction()).assertDoesNotExist()
            }
        }
    }

    @Test fun aSlowRefreshDoesNotHideWhyAnActionFailed(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val nightshift = NightshiftViewModel(app)
            fun await(condition: (de.fgna.pocketdev.nightshift.NightshiftState) -> Boolean) {
                val end = System.nanoTime() + 90_000_000_000
                while (!condition(nightshift.state.value)) {
                    assertTrue("timed out: ${nightshift.state.value}", System.nanoTime() < end)
                    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(20, java.util.concurrent.TimeUnit.MILLISECONDS)
                    Thread.sleep(5)
                }
            }
            nightshift.refresh()
            await { it.board != null && !it.loading }
            val answers = java.util.concurrent.CountDownLatch(1)
            board.slow = answers
            nightshift.refresh()
            nightshift.choose("claude", "claude")
            await { it.error != null && !it.acting }
            answers.countDown()
            await { !it.loading }
            assertEquals("To review its own work, claude needs a review_model.", nightshift.state.value.error)
        }
    }

    @Test fun theAnswerThatWasRequestedLastCounts(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            for (olderFirst in listOf(true, false)) {
                board.roles = JSONObject().put("implementer", "auto").put("reviewer", "auto")
                val nightshift = NightshiftViewModel(app)
                fun await(what: String, condition: () -> Boolean) {
                    val end = System.nanoTime() + 90_000_000_000
                    while (!condition()) {
                        assertTrue("$what timed out, older first: $olderFirst, ${nightshift.state.value}", System.nanoTime() < end)
                        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(20, java.util.concurrent.TimeUnit.MILLISECONDS)
                        Thread.sleep(5)
                    }
                }
                val before = board.reads.get()
                val (older, newer) = List(2) { java.util.concurrent.CountDownLatch(1) }
                board.slow = older
                nightshift.refresh()
                await("the first request") { board.reads.get() == before + 1 }
                board.slow = newer
                nightshift.choose("claude", "codex")
                await("the second request") { board.reads.get() == before + 2 }
                board.slow = null
                if (olderFirst) {
                    older.countDown()
                    await("the older answer") { nightshift.state.value.board?.reviewer == "auto" }
                    newer.countDown()
                    await("the newer answer") { !nightshift.state.value.acting }
                } else {
                    newer.countDown()
                    await("the newer answer") { !nightshift.state.value.acting }
                    older.countDown()
                    // Nothing visible tells that an answer was dropped, so it gets the time to arrive.
                    val end = System.nanoTime() + 1_500_000_000
                    await("the older answer") { System.nanoTime() > end }
                }
                assertEquals("older first: $olderFirst", "codex", nightshift.state.value.board!!.reviewer)
            }
        }
    }

    /** #289: the real files and the real installer; systemd, GitHub and the agents are made up. */
    @Test fun nightshiftIsInstalledAndUpdatedFromTheApp(): Unit = LocalSshd().use { sshd ->
        fun tool(name: String, script: String) = File(sshd.home, "tools/$name").apply { parentFile!!.mkdirs(); writeText("#!/bin/bash\n$script\n"); setExecutable(true, false) }
        val at = "$"
        tool("systemctl", """
            case "@2" in restart) [ ! -e "@HOME/pid" ] || kill "@(cat "@HOME/pid")"; rm -f "@HOME/pid"; [ ! -e "@HOME/.config/nightshift/config.toml" ] || {
              # Nightshift ends the process group of this command, so the board has to have left it.
              setsid bash -c 'echo @@ > "@HOME/pid"; exec "@HOME/.local/bin/nightshift" board' >"@HOME/board.log" 2>&1 </dev/null &
              until [ -s "@HOME/pid" ]; do sleep 0.02; done; } ;; esac
        """.trimIndent().replace("@", at))
        File(sshd.home, "open-issues.json").writeText(JSONArray().put(
            card(42, "open", "A newly created issue").put("repo", "example/weather-app")
                .put("state", "open").put("body", "- [ ] It works").put("author_association", "OWNER")
                .put("html_url", "https://github.com/example/weather-app/issues/42")
                .put("created_at", "2026-12-01T00:00:00Z").put("updated_at", "2026-12-09T00:00:00Z")
        ).toString())
        tool("gh", """case "@*" in auth*) exit 1 ;; *contents*) echo '[{"name":"gradlew"},{"name":"app"}]' ;; *repos/example/weather-app/issues?state=open*) cat "@HOME/open-issues.json" ;; *) echo '[]' ;; esac""".replace("@", at))
        tool("codex", "exit 1") // The installed board reads quota without using a real agent or account.
        tool("loginctl", "echo no")
        // The login shell finds the tools too.
        for (profile in listOf(".profile", ".bashrc", ".zshenv")) File(sshd.home, profile).writeText("export PATH=\"${at}HOME/tools:${at}PATH\"\n")
        // Not a port the system hands out by itself: another connection could take it while the board restarts.
        val port = (20_000..30_000).shuffled().first { runCatching { java.net.ServerSocket(it).close() }.isSuccess }
        SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
        app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
        val nightshift = NightshiftViewModel(app)
        fun await(what: String, condition: (NightshiftState) -> Boolean) {
            val end = System.nanoTime() + 90_000_000_000
            while (!condition(nightshift.state.value)) {
                assertTrue("$what timed out: ${nightshift.state.value} ${File(sshd.home, "board.log").takeIf { it.exists() }?.readText()}", System.nanoTime() < end)
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(20, java.util.concurrent.TimeUnit.MILLISECONDS)
                Thread.sleep(5)
            }
        }
        try {
            nightshift.refresh()
            await("the look") { !it.loading }
            assertEquals(NightshiftSetup.MISSING to null, nightshift.state.value.let { it.setup to it.error })
            nightshift.install()
            await("the installation") { !it.acting }
            assertEquals(null, nightshift.state.value.error)
            assertEquals("a repository is needed first", NightshiftSetup.EMPTY, nightshift.state.value.setup)
            assertTrue("${nightshift.state.value.hints}", nightshift.state.value.hints.any { "gh auth login" in it })

            File(sshd.home, ".config/nightshift").mkdirs()
            File(sshd.home, ".config/nightshift/config.toml").writeText("board_port = $port\n[repos.\"example/other\"]\ntest = \"true\"\n")
            nightshift.addRepository("example/weather-app", automerge = true)
            await("the repository") { !it.acting }
            assertEquals(File(sshd.home, "board.log").takeIf { it.exists() }?.readText(), null, nightshift.state.value.error)
            assertEquals(listOf("example/other", "example/weather-app"), nightshift.state.value.board!!.repositories)
            assertFalse("the version of the app", nightshift.state.value.outdated)
            val issue = nightshift.state.value.board!!.openIssues().single()
            assertEquals(java.time.Instant.parse("2026-12-01T00:00:00Z"), issue.createdAt)
            assertEquals(java.time.Instant.parse("2026-12-09T00:00:00Z"), issue.updatedAt)
            for (on in listOf(false, true)) {
                nightshift.setAutomerge("example/other", on)
                await("the change") { !it.acting }
                assertEquals(null, nightshift.state.value.error)
                assertEquals(if (on) emptyList() else listOf("example/other"), nightshift.state.value.board!!.manual)
            }

            // Whatever else is there is replaced, but not during a run.
            val command = File(sshd.home, ".local/bin/nightshift")
            val program = Regex("lib/nightshift/([0-9a-f]{12})/").find(command.readText())!!.groupValues[1]
            val folder = File(sshd.home, ".local/lib/nightshift")
            assertTrue(File(folder, program).renameTo(File(folder, "0".repeat(12))))
            command.writeText(command.readText().replace(program, "0".repeat(12)))
            ProcessBuilder(File(sshd.home, "tools/systemctl").path, "--user", "restart").apply {
                // The server has its own home, whatever this machine has set, such as XDG_CONFIG_HOME on GitHub.
                environment().apply {
                    keys.removeAll { it.startsWith("XDG_") }
                    put("HOME", sshd.home.path)
                    put("PATH", File(sshd.home, "tools").path + File.pathSeparator + get("PATH").orEmpty())
                }
            }.start().waitFor()
            await("the other version") { state -> if (!state.loading && !state.outdated) nightshift.refresh(); state.outdated }
            val lock = File(sshd.home, ".local/share/nightshift/lock")
            val run = ProcessBuilder("flock", lock.path, "cat").start()
            try {
                await("the lock") { ProcessBuilder("flock", "-n", lock.path, "true").start().waitFor() != 0 }
                nightshift.install()
                await("the refusal") { !it.acting }
                assertEquals("Nothing was changed, because a run is active.", nightshift.state.value.error)
            } finally {
                run.outputStream.close()
                run.waitFor()
            }
            nightshift.install()
            await("the update") { !it.acting && !it.loading }
            assertEquals(null to false, nightshift.state.value.let { it.error to it.outdated })
        } finally {
            File(sshd.home, "pid").takeIf { it.exists() }?.let { ProcessBuilder("kill", it.readText().trim()).start().waitFor() }
        }
    }

    @Test fun theNextStepOfAnInstallationIsOffered() {
        val model = NightshiftViewModel(app)
        var state by androidx.compose.runtime.mutableStateOf(NightshiftState(enabled = true, setup = NightshiftSetup.MISSING, version = "new"))
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme { androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) { NightshiftScreen(model, state, listOf("example/weather-app"), {}) } } } }
            fun button(text: String) = compose.onNode(hasText(text) and hasClickAction())
            button("Install Nightshift").assert(SemanticsMatcher.expectValue(SuggestedKey, true))
            screenshot(scenario, "nightshift-install")
            state = state.copy(setup = NightshiftSetup.EMPTY)
            button("Choose repositories").performClick()
            compose.onNodeWithContentDescription("Add example/weather-app").assertExists()
        }
        // With a board, steps that are left for the owner are shown until they are done.
        FakeBoard().use { fake ->
            val steps = JSONArray().put(JSONObject().put("repo", "example/weather-app").put("number", 12).put("pull", 14).put("steps", JSONArray(listOf("Register the app", "Add the key"))))
            state = NightshiftState(enabled = true, board = NightshiftBoard.parse(fake.state().put("steps", steps), ""))
            ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme { androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) { NightshiftScreen(model, state, emptyList(), {}) } } } }
                compose.onNode(hasText("Left for you in weather-app #14: 2 steps") and hasClickAction()).performScrollTo().performClick()
                screenshot(scenario, "nightshift-steps")
                compose.onNodeWithText("• Add the key").assertExists()
                for (action in listOf("Open pull request", "Done")) compose.onNodeWithText(action).assertExists()
                compose.onNodeWithText("Later").performClick()
                compose.onNodeWithText("Done").assertDoesNotExist()
            }
        }
    }

    private fun picture(scenario: ActivityScenario<InteractiveMainActivity>, name: String) = screenshot(scenario, name)

    private fun screenshot(scenario: ActivityScenario<out android.app.Activity>, name: String) = System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
        compose.waitForIdle()
        scenario.onActivity { activity ->
            val view = activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun modelSettingsAreReachableFromActiveAndIdleBoardWithoutMutations(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            NightshiftWatch.preferences(app).edit().putBoolean("enabled", true).commit()
            board.active = true
            ActivityScenario.launch(InteractiveMainActivity::class.java).use {
                fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, 90_000)
                fun click(matcher: SemanticsMatcher) {
                    val enabled = matcher and hasClickAction() and isEnabled()
                    waitFor(enabled)
                    compose.onAllNodes(enabled).onLast().performSemanticsAction(SemanticsActions.OnClick)
                }
                click(hasText("Nightshift"))
                for (active in listOf(true, false)) {
                    if (!active) {
                        board.active = false
                        click(hasText("Refresh"))
                    }
                    waitFor(hasText(if (active) "Stop run" else "Start now"))
                    if (compose.onAllNodes(hasText("Model settings")).fetchSemanticsNodes().isEmpty()) click(hasText("Run settings"))
                    waitFor(hasText("Implements"))
                    waitFor(hasText("Reviews"))
                    click(hasText("Model settings"))
                    waitFor(hasText("Reviews its own work with"))
                    waitFor(hasText("effort: instant"))
                    waitFor(hasText("effort: medium"))
                    waitFor(hasText("effort: high"))
                    click(hasContentDescription("Back"))
                    waitFor(hasText("Run settings"))
                    waitFor(hasText(if (active) "Stop run" else "Start now"))
                    assertTrue("Navigation must not write server settings or start/stop runs", board.requests.isEmpty())
                    assertEquals(active, board.active)
                }
            }
        }
    }

    @Test fun unavailableCapacitySettingCannotBeToggled(): Unit = FakeBoard().use { fake ->
        fake.spare = null
        val board = NightshiftBoard.parse(fake.state(), "")
        assertFalse(board.spare.available)
        val model = NightshiftViewModel(app)
        ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { it.setContent { de.fgna.pocketdev.ui.PocketDevTheme {
                androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) {
                    NightshiftScreen(model, NightshiftState(board = board), emptyList(), {})
                }
            } } }
            compose.onNodeWithText("Start before capacity expires").assertIsNotEnabled()
            compose.onNodeWithText("Capacity-expiry starts are unavailable on this server version.").assertExists()
            compose.onNodeWithText("Run settings").performClick()
            compose.onNodeWithText("Model settings").assertIsEnabled()
        }
    }

    @Test fun aRunCanStartByItselfBeforeCapacityExpires(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
                fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, 90_000)
                fun click(matcher: SemanticsMatcher) {
                    waitFor(matcher and hasClickAction() and isEnabled())
                    compose.onAllNodes(matcher and hasClickAction() and isEnabled()).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                fun startStandsOut(expected: Boolean) = waitFor(hasText("Start now") and isEnabled() and SemanticsMatcher.expectValue(SuggestedKey, expected))
                val switch = hasText("Start before capacity expires")
                board.state().getJSONArray("cards").let { cards -> (0 until cards.length()).map(cards::getJSONObject) }.forEach {
                    // Everything is queued, so nothing else needs the owner.
                    it.put("column", "queued").put("ready", false).put("question", false)
                }
                click(hasText("Nightshift"))
                startStandsOut(true)
                click(switch and isOff())
                waitFor(switch and isOn() and isEnabled())
                val starts = "Starts " + android.text.format.DateUtils.formatDateTime(app, board.spareAt * 1000, android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or android.text.format.DateUtils.FORMAT_ABBREV_WEEKDAY or android.text.format.DateUtils.FORMAT_SHOW_TIME) + " to use up"
                waitFor(hasText(starts, substring = true))
                startStandsOut(false)
                picture(scenario, "n6")
                click(switch and isOn())
                waitFor(switch and isOff() and isEnabled())
                startStandsOut(true)
                compose.onNode(hasText(starts, substring = true)).assertDoesNotExist()
                assertEquals(listOf("/api/spare" to true, "/api/spare" to false), board.requests.map { (path, body) -> path to body.getBoolean("on") })
            }
        }
    }

    @Test fun theOwnerSetsTheWeeklyReset(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            board.codexUsed = 30.0
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
                fun waitFor(text: String) = compose.waitUntilAtLeastOneExists(hasText(text, substring = true), 90_000)
                fun click(text: String) {
                    val button = hasText(text) and hasClickAction() and isEnabled()
                    compose.waitUntilAtLeastOneExists(button, 90_000)
                    compose.onAllNodes(button).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                fun sent(count: Int) = compose.waitUntil(90_000) { compose.onAllNodes(isRoot()).fetchSemanticsNodes(); board.requests.size == count }
                val zone = java.time.ZoneId.systemDefault().id
                click("More"); click("Nightshift"); waitFor("Weekly reset")
                click("As reported") // the last one is Codex
                waitFor("Weekly reset of Codex"); waitFor("In the time zone of this phone, $zone.")
                click("Monday ▾"); click("Friday")
                waitFor("Friday ▾")
                click("Save"); sent(1)
                board.requests[0].let { (path, body) ->
                    assertEquals("/api/reset", path)
                    assertEquals(listOf("codex", 5, "09:00", zone), listOf("agent", "day", "at", "zone").map(body::get))
                }
                waitFor("Fri 09:00"); waitFor("Saved for Codex.")
                screenshot(scenario, "n10")
                click("Fri 09:00"); waitFor("Friday ▾"); click("As reported"); sent(2)
                assertEquals("", board.requests[1].second.getString("at"))
                // #343: an older version refuses this, so it is not offered.
                waitFor("Saved for Codex.")
                board.version = "older"
                click("More"); click("Nightshift"); waitFor("Update Nightshift above first.")
                compose.onAllNodes(hasText("As reported") and hasClickAction() and isEnabled()).assertCountEquals(0)
            }
        }
    }

    /** #404: nobody has to know the names of the models of Codex. */
    @Test fun theModelsOfCodexAreChosenFromItsOwnList(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            val names = JSONArray().put(JSONObject().put("id", "big-1").put("name", "Big 1")).put(JSONObject().put("id", "fast-1").put("name", "Fast 1"))
            board.models.remove("claude")
            board.models.put("codex", JSONObject().put("model", "").put("review_model", "").put("models", JSONObject()).put("choices", names))
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
                fun waitFor(text: String) = compose.waitUntilAtLeastOneExists(hasText(text, substring = true), 90_000)
                fun click(text: String) {
                    val button = hasText(text) and hasClickAction() and isEnabled()
                    compose.waitUntilAtLeastOneExists(button, 90_000)
                    compose.onAllNodes(button).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                fun sent(count: Int) = compose.waitUntil(90_000) { compose.onAllNodes(isRoot()).fetchSemanticsNodes(); board.requests.size == count }
                click("More"); click("Nightshift"); waitFor("Reviews its own work with")
                // #406: the default has no name, and may review its own work all the same.
                click("Never ▾"); click("The same model"); sent(1)
                waitFor("The same model ▾"); waitFor("This is a weaker check"); waitFor("Default ▾")
                screenshot(scenario, "n12")
                assertEquals("""{"agent":"codex","model":"","review_model":"same","models":{}}""", board.requests[0].second.toString())
                click("The same model ▾"); click("Never"); sent(2)
                click("Default ▾"); click("Big 1"); sent(3)
                click("Never ▾")
                compose.waitUntilAtLeastOneExists(hasText("Fast 1"), 90_000)
                compose.onNodeWithText("Big 1").assertDoesNotExist() // that is "The same model"
                click("Fast 1"); sent(4)
                waitFor("Fast 1 ▾")
                screenshot(scenario, "n11")
                assertEquals("""{"agent":"codex","model":"big-1","review_model":"fast-1","models":{}}""", board.requests[3].second.toString())
            }
        }
    }

    @Test fun aResetInAnotherTimeZoneNamesIt() {
        val day = java.time.DayOfWeek.MONDAY
        assertEquals("Mon 09:00", WeeklyReset(day, "09:00").inWords)
        val other = if (java.time.ZoneId.systemDefault().id == "Asia/Tokyo") "Europe/Berlin" else "Asia/Tokyo"
        assertEquals("Mon 09:00, $other", WeeklyReset(day, "09:00", other).inWords)
    }

    @Test fun theBoardTellsWhatItemsCost() {
        fun result(vararg values: Pair<String, Any>) = JSONObject(mapOf("items" to 8, "merged" to 5, "corrections" to 0.6, "used" to 3.2, *values))
        FakeBoard().use { fake ->
            fake.results = JSONObject()
                .put("weeks", JSONArray().put(result("week" to "2026 week 51", "used" to JSONObject.NULL)).put(result("week" to "2026 week 52")))
                .put("models", JSONArray().put(result("agent" to "claude", "model" to "", "effort" to "")).put(result("agent" to "claude", "model" to "opus", "effort" to "high", "corrections" to 1.0)))
            val state = fake.state()
            state.getJSONArray("cards").getJSONObject(0).put("model", "opus").put("used", 4.24)
            val board = NightshiftBoard.parse(state, "")
            assertEquals(listOf("Week 52" to "5 of 8 merged · 0.6 corrections · about 3.2 % of the week", "Week 51" to "5 of 8 merged · 0.6 corrections"), board.weeks.map { it.title to it.inWords })
            assertEquals(listOf("Claude, default model", "opus, effort: high"), board.byModel.map { it.title })
            assertTrue(board.byModel.last().inWords.contains("1.0 corrections"))
            assertEquals("opus" to 4.24, board.items.first().run { model to used })
            assertEquals("" to null, board.items.last().run { model to used })
        }
    }

    /** #258: what a chat outside Nightshift needs, read and changed by the owner before it is copied. */
    @Test fun aTaskIsCopiedForAChatOutsideNightshift(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            val secret = "ghp_" + "a1B2".repeat(9)
            File(sshd.home, ".local/bin/gh").apply {
                val issue = JSONObject().put("title", "Rename the button").put("body", "It's \"unclear\".\n\n- [ ] A \\ new name\nUse $secret")
                writeText("#!/bin/sh\ncase \"${'$'}2\" in\n repos/me/app/issues/2) cat <<'END'\n$issue\nEND\n;;\n repos/me/app/commits/HEAD) echo 1234abcd ;;\n *) echo \"gh: Not Found\" >&2; exit 1 ;;\nesac\n")
                setExecutable(true, false)
            }
            for (profile in listOf(".profile", ".bashrc", ".zshenv")) File(sshd.home, profile).writeText("export PATH=\"${'$'}HOME/.local/bin:${'$'}PATH\"\n")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
                fun click(matcher: SemanticsMatcher) {
                    val button = matcher and hasClickAction() and isEnabled()
                    compose.waitUntilAtLeastOneExists(button, 90_000)
                    compose.onAllNodes(button).onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                click(hasText("Nightshift"))
                compose.waitUntilAtLeastOneExists(hasText("No run is active"), 90_000)
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasContentDescription("Options for #2"))
                compose.onNodeWithContentDescription("Options for #2").performClick()
                click(hasText("Copy task"))
                val field = hasSetTextAction() and hasText("Rename the button", substring = true)
                compose.waitUntilAtLeastOneExists(field, 90_000)
                picture(scenario, "nightshift-task")
                fun value() = compose.onNode(field).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
                for (part in listOf("It's \"unclear\".", "A \\ new name", "Revision: 1234abcd", "Which \"name\" should it have?", "Use <redacted>")) assertTrue("$part in ${value()}", part in value())
                assertFalse(secret in value())
                compose.onNode(field).performTextReplacement("Rename the button, short")
                click(hasText("Copy"))
                val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                assertEquals("Rename the button, short", clipboard.primaryClip!!.getItemAt(0).text.toString())
                compose.onNode(field).assertDoesNotExist()
            }
        }
    }

    @Test fun resultsAndTheAgeOfTheLimitsAreShown(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            val result = JSONObject().put("items", 8).put("merged", 5).put("corrections", 0.6).put("used", 3.2)
            fun with(name: String, value: String) = JSONObject(result.toString()).put(name, value)
            board.results = JSONObject().put("weeks", JSONArray().put(with("week", "2026 week 52")))
                .put("models", JSONArray().put(with("model", "opus").put("effort", "high")).put(with("model", "haiku").put("effort", "instant")))
            board.cards[2].put("column", "merged").put("ready", false).put("note", "").put("model", "opus").put("used", 4.24)
            board.cards.removeAt(1) // leaves room for the list below
            board.readAt = System.currentTimeMillis() / 1000 - 7_200
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
                fun waitFor(text: String) = compose.waitUntilAtLeastOneExists(hasText(text, substring = true), 90_000)
                fun click(text: String) {
                    val button = hasText(text, substring = true) and hasClickAction() and isEnabled()
                    compose.waitUntilAtLeastOneExists(button, 90_000)
                    compose.onAllNodes(button).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                click("Nightshift")
                waitFor("No run is active")
                val list = compose.onNode(hasScrollToIndexAction())
                list.performScrollToNode(hasText("History and limits"))
                click("History and limits")
                waitFor("Week 52"); picture(scenario, "n7-closed")
                compose.onNode(hasText("opus, effort: high")).assertDoesNotExist()
                click("Models")
                waitFor("opus, effort: high"); waitFor("what you use at the same time counts too.")
                waitFor("Claude, as of ")
                picture(scenario, "n7")
                // Closed again, so that the list below is on the screen.
                click("History and limits")
                list.performScrollToNode(hasText("Merged 1"))
                click("Merged 1")
                waitFor("opus · about 4.2 % of the week")
                picture(scenario, "n8")
            }
        }
    }

    @Test fun severalReadyIssuesAreQueuedAtOnce(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            install(sshd, "echo '${board.url}'")
            board.cards.clear()
            fun effort(name: String) = JSONArray().put("effort: $name")
            board.cards += card(1, "open", "Add a dark theme").put("gap", "").put("labels", effort("medium"))
            board.cards += card(2, "open", "Rename the button").put("gap", "").put("labels", effort("instant"))
            board.cards += card(3, "open", "Update the parser").put("gap", "").put("labels", effort("high"))
            board.cards += card(4, "open", "Improve everything").put("gap", "lacks acceptance criteria")
            board.cards += card(5, "open", "A pull request").put("kind", "PR").put("gap", JSONObject.NULL)
            board.cards += card(6, "open", "Acceptance: is it right?").put("gap", "for you, not for an agent")
            board.refused = 3
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
                fun waitFor(text: String) = compose.waitUntilAtLeastOneExists(hasText(text, substring = true), 90_000)
                fun click(text: String) {
                    val button = hasText(text, substring = true) and hasClickAction() and isEnabled()
                    compose.waitUntilAtLeastOneExists(button, 90_000)
                    compose.onAllNodes(button).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                click("Nightshift")
                // What is for the owner is not offered in the list, but can still be found.
                waitFor("Open 5"); compose.onAllNodes(hasText("Acceptance: is it right?")).assertCountEquals(0)
                click("Queue issues: 3 ready")
                waitFor("Lacks acceptance criteria")
                waitFor("Acceptance: is it right?"); waitFor("For you, not for an agent")
                compose.onNode(hasText("Queue") and hasClickAction()).assertIsNotEnabled()
                click("Add a dark theme"); click("Update the parser")
                waitFor("Queue 2")
                picture(scenario, "n9")
                click("Queue 2")
                waitFor("1 of 2 are queued.")
                waitFor("app #3: This item is closed.")
                assertEquals(listOf(1, 3), board.requests.filter { it.first == "/api/queue" }.map { it.second.getInt("number") })
                compose.waitUntil(90_000) { compose.onAllNodes(hasText("Add a dark theme")).fetchSemanticsNodes().isEmpty() }
                // What could not be queued is still chosen.
                board.refused = 0
                click("Select all"); click("Queue 2"); waitFor("2 issues are queued."); waitFor("No other issue is ready for an agent.")
            }
        }
    }

    @Test fun stepsForTheOwnerAreCountedPerProject() {
        FakeBoard().use { fake ->
            assertEquals(emptyList<Any>(), NightshiftBoard.parse(fake.state(), "").ownerSteps)
            val state = fake.state().put("steps", JSONArray()
                .put(JSONObject().put("repo", "example/weather-app").put("number", 12).put("pull", 14).put("steps", JSONArray(listOf("Register the app"))))
                .put(JSONObject().put("repo", "example/notes").put("number", 3).put("pull", 3).put("steps", JSONArray())))
            val found = NightshiftBoard.parse(state, "").ownerSteps
            assertEquals(listOf("Left for you in weather-app #14: 1 step", "Left for you in notes #3"), found.map { it.inWords })
            assertEquals(listOf(12, 3), found.map { it.number })
        }
    }

    @Test fun missingPullInLegacyOwnerStepsDoesNotHideModelsOrTheBoard() {
        FakeBoard().use { fake ->
            fake.models.getJSONObject("claude").put("model", "sonnet")
            fun row(number: Int) = JSONObject().put("repo", "example/weather-app")
                .put("number", number).put("steps", JSONArray(listOf("Register the app")))
            val state = fake.state().put("steps", JSONArray()
                .put(row(12))
                .put(row(13).put("pull", JSONObject.NULL))
                .put(row(14).put("pull", 24)))
            val board = NightshiftBoard.parse(state, "")
            assertEquals("sonnet", board.models.single().model)
            assertEquals(3, board.items.size)
            assertEquals(listOf(12, 13, 14), board.ownerSteps.map { it.number })
            assertEquals(listOf(null, null, 24), board.ownerSteps.map { it.pull })
            assertEquals(listOf(12, 13, 24), board.ownerSteps.map { it.referenceNumber })
            assertEquals(listOf(
                "https://github.com/example/weather-app/issues/12",
                "https://github.com/example/weather-app/issues/13",
                "https://github.com/example/weather-app/pull/24",
            ), board.ownerSteps.map { it.url })
            assertEquals("Left for you in weather-app #12: 1 step", board.ownerSteps.first().inWords)
            assertEquals(listOf("Register the app"), board.ownerSteps.first().steps)
        }
    }

    @Test fun acceptanceCountFromNewerBoardKeepsModelSettingsReadable() {
        FakeBoard().use { fake ->
            fake.models.getJSONObject("claude").put("model", "sonnet")
            val state = fake.state().put("steps", JSONArray()
                .put(JSONObject().put("repo", "example/weather-app").put("number", 19).put("count", 2)))
            val board = NightshiftBoard.parse(state, "")
            assertEquals("sonnet", board.models.single().model)
            assertEquals(3, board.items.size)
            val acceptance = board.ownerSteps.single()
            assertEquals(2, acceptance.acceptanceCount)
            assertEquals("Left for you in weather-app: 2 steps", acceptance.inWords)
            assertEquals("https://github.com/example/weather-app/issues/19", acceptance.url)
            assertTrue(acceptance.steps.isEmpty())
        }
    }

    /** Until it is updated, for example during a run, an older version is still shown. */
    @Test fun aVersionFromBeforeTheMoveIsShownAndReplaced() {
        FakeBoard().use { fake ->
            val state = fake.state()
            for (name in listOf("version", "models", "spare", "results", "capacity")) state.remove(name)
            fake.cards[0].remove("gap")
            val old = NightshiftBoard.parse(state, "")
            assertEquals(3, old.items.size)
            assertEquals(emptyList<Any>(), old.candidates)
            assertFalse(old.capacity)
            assertTrue(NightshiftState(board = old, version = "new").outdated)
            assertFalse(NightshiftState(board = NightshiftBoard.parse(fake.state(), ""), version = NightshiftPackage.of(app).version).outdated)
        }
    }

    @Test fun repositoriesAreChosenFromTheProjects(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            val list = "'${board.repositories.path}'"
            install(sshd, """
                case "@1" in
                  board) echo '${board.url}' ;;
                  add) if [ "@2" = --no-merge ]; then shift; echo "@3" >> '${board.manual.path}'; fi
                    if [ "@3" = me/empty ]; then echo 'nightshift: no known test setup in me/empty.' >&2; exit 2; fi; echo "@3" >> $list ;;
                  remove) grep -vxF -- "@3" $list > $list.new; mv $list.new $list ;;
                esac
            """.trimIndent().replace("@", "$"))
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val names = listOf("Me/App", "me/empty", "you/game", "me/game", "", "me/game")
            names.forEachIndexed { index, name ->
                ProjectConfigRepository(app).upsert(ProjectConfig(id = "p$index", name = "Project $index", remotePath = "/srv/p$index", testCommand = "", buildCommand = "", githubRepository = name), makeActive = false)
            }
            app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
                fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, 90_000)
                fun click(matcher: SemanticsMatcher) {
                    val button = matcher and hasClickAction() and isEnabled()
                    waitFor(button)
                    compose.onAllNodes(button).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                click(hasText("Nightshift")); click(hasText("All repositories ▾")); click(hasText("Add or remove…"))
                compose.onNode(hasContentDescription("Remove me/app")).assertIsNotEnabled()
                compose.onNode(hasContentDescription("Add Me/App")).assertDoesNotExist()
                click(hasContentDescription("Add me/empty"))
                waitFor(hasText("no known test setup in me/empty."))
                waitFor(hasText("Test command"))
                compose.onNode(hasText("Add") and hasClickAction()).assertIsNotEnabled()
                click(hasText("Cancel"))
                assertEquals("", board.manual.readText())
                click(hasText("Merge new repositories automatically") and isOn())
                click(hasContentDescription("Add me/game"))
                waitFor(hasText("Repositories (2)")); waitFor(hasContentDescription("Remove me/game")); waitFor(hasText("me · merged by you"))
                assertEquals(listOf("me/game"), board.manual.readLines())
                waitFor(hasContentDescription("Add you/game") and isEnabled())
                System.getenv("POCKETDEV_SCREENSHOTS")?.let { folder ->
                    scenario.onActivity { activity ->
                        val view = activity.window.decorView
                        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
                        File(folder, "repositories.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    }
                }
                click(hasContentDescription("Remove me/app"))
                waitFor(hasText("Remove app?"))
                click(hasText("Remove"))
                waitFor(hasText("Repositories (1)"))
                assertEquals(listOf("me/game"), board.repositories.readLines())
                click(hasContentDescription("Back"))
                waitFor(hasText("No run is active"))
                screenshot(scenario, "nightshift-filter")
                click(hasText("Run settings")); click(hasText("Repositories (1)"))
                waitFor(hasContentDescription("Add you/game"))
            }
        }
    }

    @Test fun aMissingTestCommandIsAddedOverSshWithTheMergeChoice(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            val command = "printf '%s' \"quoted @value\" && python3 scripts/check.py\necho \"\$(pwd)\""
            val captured = File(sshd.home, "test-command")
            install(sshd, """
                case "@1" in
                  board) echo '${board.url}' ;;
                  add) if [ "@2" = --no-merge ]; then shift; merge=no; fi
                    if [ -z "@4" ]; then echo 'nightshift: no known test setup in example/island-game.' >&2; exit 2; fi
                    printf '%s' "@4" > '${captured.path}'
                    echo "@3" >> '${board.repositories.path}'
                    if [ "@merge" = no ]; then echo "@3" >> '${board.manual.path}'; fi ;;
                esac
            """.trimIndent().replace("@", "$"))
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val model = NightshiftViewModel(app)
            model.setEnabled(true)
            ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { it.setContent {
                    val state by model.state.collectAsState()
                    de.fgna.pocketdev.ui.PocketDevTheme {
                        androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) {
                            NightshiftScreen(model, state, listOf("example/island-game"), {})
                        }
                    }
                } }
                fun click(matcher: SemanticsMatcher) {
                    val button = matcher and hasClickAction() and isEnabled()
                    compose.waitUntilAtLeastOneExists(button, 90_000)
                    compose.onNode(button).performClick()
                }
                click(hasText("All repositories ▾")); click(hasText("Add or remove…"))
                click(hasText("Merge new repositories automatically") and isOn())
                click(hasContentDescription("Add example/island-game"))
                compose.waitUntilAtLeastOneExists(hasText("Test command"), 90_000)
                compose.onNode(hasText("Test command")).performTextInput(command)
                click(hasText("Add"))
                compose.waitUntilAtLeastOneExists(hasContentDescription("Remove example/island-game"), 90_000)
                assertEquals(command, captured.readText())
                assertEquals(listOf("example/island-game"), board.manual.readLines())
                assertTrue(board.requests.isEmpty())
                click(hasContentDescription("Back"))
                compose.waitUntilAtLeastOneExists(hasText("No run is active"), 90_000)
                compose.onNodeWithText("The values below are older.").assertDoesNotExist()
            }
        }
    }

    @Test fun onlyAFailedBoardLoadMarksTheValuesAsOlder(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            val fail = File(sshd.home, "fail-board")
            install(sshd, "[ ! -e '${fail.path}' ] || { echo 'board unavailable' >&2; exit 2; }; echo '${board.url}'")
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            val model = NightshiftViewModel(app)
            model.setEnabled(true)
            ActivityScenario.launch(androidx.activity.ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { it.setContent {
                    val state by model.state.collectAsState()
                    de.fgna.pocketdev.ui.PocketDevTheme {
                        androidx.compose.runtime.CompositionLocalProvider(de.fgna.pocketdev.ui.LocalNightshiftShown provides true) {
                            NightshiftScreen(model, state, emptyList(), {})
                        }
                    }
                } }
                fun waitFor(text: String) = compose.waitUntilAtLeastOneExists(hasText(text), 90_000)
                waitFor("No run is active")
                model.choose("claude", "claude")
                waitFor("To review its own work, claude needs a review_model.")
                compose.onNodeWithText("The values below are older.").assertDoesNotExist()
                fail.createNewFile()
                model.refresh()
                waitFor("The values below are older.")
                assertTrue(model.state.value.board != null)
                fail.delete()
                model.refresh()
                compose.waitUntilDoesNotExist(hasText("The values below are older."), 90_000)
            }
        }
    }

    /** #430: the switch shows what the server has set, also after a change that failed. */
    @Test fun automaticMergingIsSetInTheProject(): Unit = LocalSshd().use { sshd ->
        FakeBoard().use { board ->
            board.repositories.writeText("me/app\nme/site\n")
            val refuse = File(sshd.home, "refuse")
            install(sshd, """
                case "@1" in
                  board) echo '${board.url}' ;;
                  automerge) if [ -e '${refuse.path}' ]; then echo 'nightshift: the disk is full' >&2; exit 2; fi
                    echo "@*" >> '${sshd.home.path}/calls'; if [ "@4" = off ]; then echo "@3" > '${board.manual.path}'; else : > '${board.manual.path}'; fi ;;
                esac
            """.trimIndent().replace("@", "$"))
            SshProfileRepository(app).save(sshd.profile, sshd.clientKey)
            for ((id, name) in listOf("Shop" to "Me/Site", "Other" to "me/other")) ProjectConfigRepository(app).upsert(
                ProjectConfig(id = id, name = id, remotePath = "/srv/$id", testCommand = "", buildCommand = "", githubRepository = name), makeActive = false,
            )
            app.getSharedPreferences("pocketdev-nightshift", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).commit()
            ActivityScenario.launch(InteractiveMainActivity::class.java).use { scenario ->
                fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, 90_000)
                fun click(matcher: SemanticsMatcher) {
                    val button = matcher and hasClickAction() and isEnabled()
                    waitFor(button)
                    compose.onAllNodes(button).onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
                }
                val merges = hasText("Nightshift merges automatically")
                val vm = androidx.lifecycle.ViewModelProvider(activityOf(scenario))[PocketDevViewModel::class.java]
                click(hasText("Workspace"))
                scenario.onActivity { vm.openProjectEditor("Shop") }
                click(merges and isOn())
                waitFor(merges and isOff() and isEnabled())
                screenshot(scenario, "project-automerge")
                assertEquals(listOf("automerge -- me/site off"), File(sshd.home, "calls").readLines())
                refuse.createNewFile()
                click(merges and isOff())
                waitFor(hasText("the disk is full"))
                compose.onNode(merges).assertIsOff()
                refuse.delete()
                click(merges and isOff())
                waitFor(merges and isOn() and isEnabled())
                compose.onNode(hasText("the disk is full")).assertDoesNotExist()
                scenario.onActivity { vm.closeProjectEditor(); vm.openProjectEditor("Other") }
                waitFor(hasText("Edit project"))
                compose.onNode(merges).assertDoesNotExist()
            }
        }
    }

    private fun activityOf(scenario: ActivityScenario<InteractiveMainActivity>): InteractiveMainActivity {
        lateinit var found: InteractiveMainActivity
        scenario.onActivity { found = it }
        return found
    }

    @Test fun theKeyIsNoArgumentAndProblemsAreNamed() {
        for (shell in listOf("bash", "dash")) {
            val home = java.nio.file.Files.createTempDirectory("pocketdev-nightshift").toFile()
            fun run(script: String): String {
                val process = ProcessBuilder(shell, "-c", script).redirectErrorStream(true).apply {
                    // The machine that runs this test may have Nightshift itself.
                    environment().putAll(mapOf("HOME" to home.path, "PATH" to "/usr/bin:/bin"))
                }.start()
                return process.inputStream.bufferedReader().readText().also { process.waitFor() }
            }
            try {
                val bin = File(home, ".local/bin").apply { mkdirs() }
                val load = NightshiftScripts.load(fresh = true)
                assertEquals("Nightshift is not installed on this server.", run(load).trim())
                fun tool(name: String, text: String) = File(bin, name).apply { writeText("#!/bin/sh\n$text\n"); setExecutable(true) }
                tool("nightshift", "echo 'http://10.0.0.1:8790/#$key'")
                tool("curl", "echo \"\$@\" > '$home/arguments'; cat > '$home/config'; printf '{\"error\": \"no\"}\\n%s' 'POCKETDEV_NIGHTSHIFT_STATUS:403'")
                val refused = assertThrows(IllegalStateException::class.java) { NightshiftScripts.parse(run(load)) }
                assertEquals("no", refused.message)
                val arguments = File(home, "arguments").readText()
                assertFalse(key in arguments)
                assertEquals("http://10.0.0.1:8790/api/board?fresh", arguments.trim().substringAfterLast(' '))
                assertEquals("header = \"X-Nightshift-Key: $key\"", File(home, "config").readLines().first())
                tool("curl", "exit 7")
                assertEquals("The Nightshift board does not answer. Run on the server: systemctl --user restart nightshift-board", run(load).trim())
                tool("nightshift", "echo 'nightshift: no configuration' >&2; exit 2")
                assertEquals("nightshift: no configuration", run(load).trim())
            } finally {
                home.deleteRecursively()
            }
        }
    }
}
