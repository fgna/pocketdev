package de.fgna.pocketdev.localmodel

import android.app.ActivityManager
import android.content.ComponentName
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.shadows.ShadowBuild

/** The side of the app; the service is replaced by one that follows a script. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class IsolatedModelRunnerTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val name get() = ComponentName(app, LocalModelService::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val calls = mutableListOf<String>()
    private lateinit var callback: IModelCallback
    private val service = object : IModelService.Stub() {
        override fun load(file: ParcelFileDescriptor, library: String, contextSize: Int, threads: Int, callback: IModelCallback) {
            this@IsolatedModelRunnerTest.callback = callback
            calls += "load"
        }
        override fun ask(question: String) { calls += question }
        override fun cancel() { calls += "cancel" }
    }

    @Before fun prepare() {
        ShadowBuild.setSupportedAbis(arrayOf("arm64-v8a"))
        memory(4_000_000_000)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(name, service)
    }

    private fun memory(free: Long) = Shadows.shadowOf(app.getSystemService(ActivityManager::class.java))
        .setMemoryInfo(ActivityManager.MemoryInfo().apply { availMem = free })

    private fun idle() = Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
    private fun file() = ParcelFileDescriptor.open(testModel(), ParcelFileDescriptor.MODE_READ_ONLY)
    private fun connections() = Shadows.shadowOf(app).boundServiceConnections
    private fun <T> Deferred<T>.failure(): String { idle(); assertTrue(isCompleted); return getCompletionExceptionOrNull()!!.message!! }

    private fun IsolatedModelRunner.loaded() = apply {
        val result = scope.async { load(file()) }
        idle()
        callback.loaded("tiny")
        idle()
        assertEquals("tiny", result.getCompleted())
    }

    @Test fun answersAndCancelsInOrder() {
        val runner = IsolatedModelRunner(app).loaded()
        val parts = mutableListOf<String>()
        val first = scope.async { runner.ask("one") { parts += it } }
        idle()
        callback.text("a"); callback.text("b"); callback.finished()
        idle()
        assertTrue(first.isCompleted)
        val second = scope.async { runner.ask("two") { parts += it } }
        idle()
        second.cancel()
        idle()
        assertFalse("the model has not stopped yet", second.isCompleted)
        callback.text("late"); callback.finished()
        idle()
        assertTrue(second.isCompleted)
        assertEquals(listOf("a", "b"), parts)
        val third = scope.async { runner.ask("three") { parts += it } }
        idle()
        callback.text("c"); callback.finished()
        idle()
        assertTrue(third.isCompleted)
        assertEquals(listOf("load", "one", "two", "cancel", "three"), calls)
        assertEquals("c", parts.last())
        runner.unload()
        assertEquals(0, connections().size)
    }

    @Test fun aLostProcessIsReportedAndReleased() {
        val runner = IsolatedModelRunner(app).loaded()
        val answer = scope.async { runner.ask("one") { } }
        idle()
        connections().single().onServiceDisconnected(name)
        assertTrue(answer.failure().startsWith("The model stopped unexpectedly."))
        assertEquals(0, connections().size)
        assertEquals("No model is loaded.", scope.async { runner.ask("two") { } }.failure())
        // While loading, too.
        val loading = scope.async { runner.load(file()) }
        idle()
        connections().single().onServiceDisconnected(name)
        assertTrue(loading.failure().startsWith("The model stopped unexpectedly."))
        assertEquals(0, connections().size)
    }

    @Test fun refusedOrCancelledLoadingEndsTheProcess() {
        val runner = IsolatedModelRunner(app)
        val refused = scope.async { runner.load(file()) }
        idle()
        callback.failed("This file cannot be used as a model.")
        assertEquals("This file cannot be used as a model.", refused.failure())
        assertEquals(0, connections().size)
        val cancelled = scope.async { runner.load(file()) }
        idle()
        assertEquals(1, connections().size)
        cancelled.cancel()
        idle()
        assertEquals(0, connections().size)
        memory(100)
        assertTrue(scope.async { runner.load(file()) }.failure().startsWith("This model needs about"))
        assertEquals("nothing is started without enough memory", 0, connections().size)
    }
}
