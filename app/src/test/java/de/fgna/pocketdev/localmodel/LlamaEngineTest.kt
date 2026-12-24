package de.fgna.pocketdev.localmodel

import android.os.ParcelFileDescriptor
import java.io.File
import java.nio.file.Files
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** The real engine, compiled for this computer. Skipped where no compiler is installed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@ConscryptMode(ConscryptMode.Mode.OFF)
class LlamaEngineTest {
    @Before fun load() = loadHostEngine()

    private fun <T> LlamaEngine.using(file: File, contextSize: Int = 512, block: LlamaEngine.(String) -> T): T = use {
        block(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { load(it.fd, contextSize, 2) })
    }

    private fun LlamaEngine.answer(question: String) = StringBuilder().also { text -> ask(question) { text.append(it) } }.toString()

    @Test fun answersFromTheFileAlone() = LlamaEngine().using(testModel()) { description ->
        assertTrue(description, description.startsWith("llama"))
        // An answer may fill the whole context, so the next one works only if nothing of it remains.
        repeat(3) {
            val text = answer("Once upon a time")
            assertTrue(text, text.length > 100 && text.contains(" the "))
        }
    }

    @Test fun cancellingEndsTheAnswerButNotTheModel() = LlamaEngine().using(testModel()) {
        val parts = mutableListOf<String>()
        ask("Once upon a time") { parts += it; if (parts.size == 3) cancel() }
        assertEquals(3, parts.size)
        assertEquals("", answer("Once"))
        proceed()
        thread { Thread.sleep(20); cancel() }
        answer("Once upon a time")
        proceed()
        assertTrue(answer("Once upon a time").length > 100)
    }

    @Test fun unusableFilesAreExplained() {
        fun problem(content: ByteArray): String {
            val file = Files.createTempFile("model", ".gguf").toFile().apply { writeBytes(content) }
            try {
                return assertThrows(IllegalStateException::class.java) { LlamaEngine().using(file) { } }.message!!
            } finally {
                file.delete()
            }
        }
        val model = testModel().readBytes()
        for (content in listOf("no model".toByteArray(), model.copyOf(5000), model.copyOf(model.size / 2), "GGUF".toByteArray() + ByteArray(100))) {
            assertTrue(problem(content), problem(content).startsWith("This file cannot be used as a model."))
        }
    }

    @Test fun tooLongQuestionsAreRefused() = LlamaEngine().using(testModel(), contextSize = 64) {
        val error = assertThrows(IllegalStateException::class.java) { answer("word ".repeat(500)) }
        assertTrue(error.message, error.message!!.startsWith("The question is too long"))
        assertTrue(answer("Once").isNotEmpty())
    }

    /** For a manual check with downloaded models: set POCKETDEV_MODELS to their folder. */
    @Test fun downloadedModelsAnswer() {
        val files = System.getenv("POCKETDEV_MODELS")?.let { File(it).listFiles() }.orEmpty().sorted()
        assumeTrue("no folder with models given", files.isNotEmpty())
        for (file in files) LlamaEngine().using(file, contextSize = 1024) { description ->
            println("$file: $description\n" + answer("What is the capital of France?"))
        }
    }
}

internal fun testModel() = File("src/test/resources/models/stories260K.gguf")

internal fun loadHostEngine() {
    val library = System.getProperty("pocketdev.llama")
    assumeTrue("the engine was not compiled for this computer", library != null)
    if (loaded) return
    // Registers its methods with the class of the calling loader, see JNI_OnLoad.
    System.load(library!!)
    loaded = true
}

private var loaded = false
