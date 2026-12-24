package de.fgna.pocketdev.localmodel

import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LocalModelViewModelTest {
    private val app get() = RuntimeEnvironment.getApplication()

    /** Runs the real engine in this process, because Robolectric starts no others. */
    private class HereRunner : ModelRunner {
        var engine: LlamaEngine? = null
        var loads = 0
        override suspend fun load(file: ParcelFileDescriptor): String = withContext(Dispatchers.IO) {
            unload()
            loads++
            file.use { LlamaEngine().also { engine = it }.load(it.fd, 256, 2) }
        }
        override suspend fun ask(question: String, onText: (String) -> Unit) = withContext(Dispatchers.IO) { engine!!.ask(question, onText) }
        override fun unload() { engine?.close(); engine = null }
    }

    private class ScriptedRunner(val steps: MutableList<suspend ((String) -> Unit) -> Unit>) : ModelRunner {
        val events = mutableListOf<String>()
        override suspend fun load(file: ParcelFileDescriptor): String { file.close(); events += "load"; return "tiny" }
        override suspend fun ask(question: String, onText: (String) -> Unit) { events += question; steps.removeAt(0)(onText) }
        override fun unload() { events += "unload" }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            assertTrue("timed out waiting for $what", System.nanoTime() < deadline)
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
    }

    private fun LocalModelViewModel.settled() = await("the answer: ${state.value}") { state.value.activity == ModelActivity.IDLE }

    private fun copy(name: String, content: ByteArray = testModel().readBytes()) = File(app.filesDir, name).apply { writeBytes(content) }

    private fun LocalModelViewModel.add(file: File, name: String) {
        chooseFile(Uri.fromFile(file))
        await("the editor: ${state.value.error}") { state.value.editing != null }
        rename(name)
        saveEditor()
    }

    @Test fun twoModelsAreKeptAndAnswerWithoutAServer() {
        loadHostEngine()
        val runner = HereRunner()
        val vm = LocalModelViewModel(app, runner)
        vm.add(copy("one.gguf"), "One")
        vm.add(copy("two.gguf"), "Two")
        assertEquals("Two", vm.state.value.collection.selected?.name)
        vm.setQuestion("Once upon a time")
        for (name in listOf("Two", "One")) {
            vm.select(vm.state.value.collection.models.first { it.name == name }.id)
            repeat(2) { vm.ask(); vm.settled() }
            assertEquals(name to null, vm.state.value.let { it.answeredBy to it.error })
            assertTrue(vm.state.value.answer.length > 100)
        }
        assertEquals("a loaded model is used again", 2, runner.loads)
        val restarted = LocalModelViewModel(app, runner).state.value.collection
        assertEquals("One", restarted.selected?.name)
        assertEquals(listOf("One" to "one.gguf", "Two" to "two.gguf"), restarted.models.map { it.name to it.fileName })
        assertTrue(restarted.models.all { it.description.startsWith("llama") && it.sizeBytes == testModel().length() })
        vm.remove(restarted.selectedId!!)
        assertEquals("Two", vm.state.value.collection.selected?.name)
        assertTrue("removing never deletes the file", File(app.filesDir, "one.gguf").exists())
        runner.unload()
    }

    @Test fun missingAndForeignFilesAreExplained() {
        val vm = LocalModelViewModel(app, ScriptedRunner(mutableListOf()))
        vm.chooseFile(Uri.fromFile(copy("notes.txt", "hello".toByteArray())))
        await("the refusal") { vm.state.value.error != null }
        assertEquals("This is not a model in GGUF format.", vm.state.value.error)
        assertNull(vm.state.value.editing)
        val file = copy("gone.gguf")
        vm.add(file, "Gone")
        file.delete()
        vm.checkFiles()
        await("the check") { vm.state.value.unavailable.isNotEmpty() }
        vm.setQuestion("Hello")
        vm.ask()
        vm.settled()
        assertEquals("The file is no longer available. Edit the model and choose the file again.", vm.state.value.error)
        // Choosing it again keeps the name.
        vm.edit(vm.state.value.collection.models.single().id)
        vm.chooseFile(Uri.fromFile(copy("moved.gguf")))
        await("the other file") { vm.state.value.editing?.fileName == "moved.gguf" }
        vm.saveEditor()
        await("the check") { vm.state.value.unavailable.isEmpty() }
        assertEquals(listOf("Gone"), vm.state.value.collection.models.map { it.name })
    }

    @Test fun stoppingAndFailingLeaveAUsableState() {
        val stopped = CompletableDeferred<Unit>()
        val runner = ScriptedRunner(mutableListOf(
            { text -> text("half"); try { awaitCancellation() } finally { stopped.complete(Unit) } },
            { throw IllegalStateException("The model stopped unexpectedly.") },
            { text -> text("done") },
        ))
        val vm = LocalModelViewModel(app, runner)
        vm.add(copy("one.gguf"), "One")
        vm.setQuestion("Hello")
        vm.ask()
        await("text") { vm.state.value.answer == "half" }
        vm.ask()
        vm.remove(vm.state.value.collection.selected!!.id)
        assertEquals("a running model stays", 1, vm.state.value.collection.models.size)
        vm.stop()
        vm.settled()
        assertTrue(stopped.isCompleted)
        assertEquals("half" to null, vm.state.value.let { it.answer to it.error })
        vm.ask(); vm.settled()
        assertEquals("The model stopped unexpectedly.", vm.state.value.error)
        vm.ask(); vm.settled()
        assertEquals("done" to null, vm.state.value.let { it.answer to it.error })
        assertEquals("after a failure it is loaded again", listOf("load", "Hello", "Hello", "unload", "load", "Hello"), runner.events)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(6, TimeUnit.MINUTES)
        assertEquals("memory is freed when idle", "unload", runner.events.last())
    }

    @Test fun phonesAreCheckedBeforeLoading() {
        val gb = 1_000_000_000L
        val arm = listOf("arm64-v8a", "armeabi-v7a")
        assertNull(PhoneRequirements.problem(gb, 2 * gb, arm))
        assertEquals(
            "This model needs about 2398 MB of memory, but only 1907 MB are free. Close other apps or choose a smaller model.",
            PhoneRequirements.problem(2 * gb, 2 * gb, arm),
        )
        assertEquals("Local models need a phone with a 64-bit ARM processor.", PhoneRequirements.problem(gb, 9 * gb, listOf("armeabi-v7a")))
        val new = "Features\t: fp asimd fphp asimdhp asimddp"
        assertEquals("pocketdev-llama-dotprod", PhoneRequirements.library("processor : 0\n$new\n$new"))
        assertEquals("pocketdev-llama", PhoneRequirements.library("$new\nFeatures\t: fp asimd"))
        assertEquals("pocketdev-llama", PhoneRequirements.library(""))
    }
}
