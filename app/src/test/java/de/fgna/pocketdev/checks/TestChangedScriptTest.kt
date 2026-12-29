package de.fgna.pocketdev.checks

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** `scripts/test-changed.sh` must rather run too much than leave out a test that belongs to the change. */
class TestChangedScriptTest {
    @get:Rule val folder = TemporaryFolder()
    private val main = "app/src/main/java/de/fgna/pocketdev"
    private val tests = "app/src/test/java/de/fgna/pocketdev"

    @Test
    fun choosesWhatFitsAndRunsEverythingInDoubt() {
        write("scripts/test-changed.sh", File("../scripts/test-changed.sh").readText())
        write("$main/data/Store.kt", "class Store\ninternal fun Store.emptied() = Store()\n")
        write("$main/preview/Alone.kt", "class Alone\n")
        write("$tests/data/StoreTest.kt", "class StoreTest\n")
        write("$tests/ScreenTest.kt", "class ScreenTest { val a = emptied() }\n")
        write("$tests/OtherTest.kt", "class OtherTest { val storefront = 1 }\n")
        bash("git init -q -b main && git add -A && git -c user.name=t -c user.email=t@example.invalid commit -qm first")

        assertTrue(chosen().startsWith("All unit tests: origin/main is unknown"))
        bash("git update-ref refs/remotes/origin/main HEAD")
        assertTrue(chosen().startsWith("All unit tests: nothing differs"))

        // The same package, and what names a declaration, also one that the change removes.
        assertEquals("2 of 3 test classes fit the change: ScreenTest StoreTest", after("$main/data/Store.kt", "class Shop\n"))
        assertEquals("1 of 3 test classes fit the change: OtherTest", after("$tests/OtherTest.kt", "class OtherTest\n"))
        assertTrue(after("docs/new.md", "Text\n").startsWith("No unit test"))
        for (file in listOf("$main/ssh/New.kt", "$main/preview/Alone.kt", "$tests/Helper.kt", "app/build.gradle.kts", "new.txt")) {
            assertTrue(file, after(file, "class Alone\n// changed\n").startsWith("All unit tests: "))
        }
    }

    private fun after(file: String, text: String): String {
        write(file, text)
        return chosen().also { bash("git reset -q --hard && git clean -fdq") }
    }

    private fun chosen() = bash("bash scripts/test-changed.sh --list").trim()

    private fun write(path: String, text: String) = File(folder.root, path).run { parentFile!!.mkdirs(); writeText(text) }

    private fun bash(script: String): String {
        val process = ProcessBuilder("bash", "-c", script).directory(folder.root).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        return output
    }
}
