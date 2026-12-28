package de.fgna.pocketdev

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** Keep the offline documentation/release gate in the existing local unit-test command. */
class DocumentationTest {
    @Test fun sharedHelpAndReleaseSynchronization() {
        val directory = File(System.getProperty("user.dir"))
        val root = if (File(directory, "scripts/documentation.py").isFile) directory else directory.parentFile
        for (arguments in listOf(
            listOf("-m", "unittest", "discover", "-s", "scripts/tests"),
            listOf("scripts/documentation.py", "--check"),
        )) {
            val process = ProcessBuilder(listOf("python3", "-B") + arguments)
                .directory(root).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            assertEquals(output, 0, process.waitFor())
        }
    }
}
