package de.fgna.pocketdev.project

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Runs the real script in a shell with a throwaway home and project. */
class AndroidSdkTest {
    private val root: File = Files.createTempDirectory("pocketdev-sdk").toFile()
    private val home = folder("home")
    private val project = folder("project")
    private val nested = "(cd android && ./gradlew test)"

    @After fun clean() { root.deleteRecursively() }

    private fun folder(path: String) = File(root, path).apply { mkdirs() }
    private fun sdk(path: String) = folder("$path/platforms").parentFile!!.path

    private fun android(folder: String) =
        File(project, folder).resolve("app").apply { mkdirs() }.resolve("build.gradle.kts").writeText("plugins { id(\"com.android.application\") }")

    /** Exit status, the SDK Gradle would see in its environment, and the message. */
    private fun prepare(command: String = nested, environment: Map<String, String> = emptyMap(), shell: String = "bash"): Triple<Int, String, String> {
        val error = File(root, "error")
        val process = ProcessBuilder(shell, "-c", AndroidSdk.prepare(command) + "\nprintf %s \"\$ANDROID_HOME\"")
            .directory(project).redirectError(error).apply {
                environment().apply {
                    clear()
                    put("PATH", "/usr/local/bin:/usr/bin:/bin")
                    put("HOME", home.path)
                    put("SHELL", "/bin/bash")
                    putAll(environment)
                }
            }.start()
        val output = process.inputStream.bufferedReader().readText()
        return Triple(process.waitFor(), output, error.readText())
    }

    @Test fun usualFolderIsPassedOnWithoutChangingTheProject() {
        android("android")
        val sdk = sdk("home/Android/Sdk")
        for (shell in listOf("bash", "sh")) {
            assertEquals(Triple(0, sdk, "PocketDev: using the Android SDK in $sdk\n"), prepare(shell = shell))
        }
        assertEquals(false, File(project, "android/local.properties").exists())
        android(".")
        assertEquals(sdk, prepare("./gradlew assembleDebug").second)
        // Own commands get the SDK too when it is found.
        assertEquals(sdk, prepare("make apk && ./gradlew test").second)
    }

    @Test fun configuredSdkWins() {
        android("android")
        sdk("home/Android/Sdk")
        val own = sdk("own sdk")
        val properties = File(project, "android/local.properties")
        properties.writeText("# mine\r\nsdk.dir = ${own.replace(":", "\\:").replace(" ", "\\ ")}\r\n")
        val before = properties.readText()
        assertEquals(Triple(0, "", ""), prepare())
        assertEquals(before, properties.readText())
        properties.writeText("other=1\n")
        assertEquals(Triple(0, own, ""), prepare(environment = mapOf("ANDROID_HOME" to own)))
        assertEquals(own, prepare(environment = mapOf("ANDROID_SDK_ROOT" to own)).second)
    }

    @Test fun variableFromTheLoginShellIsFound() {
        android("android")
        sdk("home/Android/Sdk")
        val own = sdk("own")
        // Like Ubuntu's file: it stops early unless the shell is interactive.
        File(home, ".bashrc").writeText("case \$- in *i*) ;; *) return ;; esac\necho hello\nexport ANDROID_HOME=$own\n")
        File(home, ".profile").writeText(". ~/.bashrc\n")
        assertEquals(own, prepare().second)
    }

    @Test fun wrongFolderStopsBeforeGradleAndNamesTheCorrection() {
        android("android")
        val sdk = sdk("home/Android/Sdk")
        val properties = File(project, "android/local.properties").apply { writeText("sdk.dir=/gone\nother=1") }
        val (status, _, message) = prepare()
        assertEquals(1, status)
        assertTrue(message, message.contains("android/local.properties names the Android SDK /gone"))
        assertTrue(message, message.contains("echo \"sdk.dir=$sdk\" >> \"android/local.properties\""))
        assertEquals("sdk.dir=/gone\nother=1", properties.readText())
        // The suggested line takes effect because the last one counts.
        properties.writeText("sdk.dir=/gone\nother=1\nsdk.dir=$sdk\n")
        assertEquals(0, prepare().first)
    }

    @Test fun missingSdkStopsOnlyAndroidProjects() {
        assumeTrue(listOf("/opt/android-sdk", "/opt/android/sdk", "/usr/local/share/android-sdk", "/usr/local/android-sdk", "/usr/lib/android-sdk").none { File(it).exists() })
        File(project, "build.gradle").writeText("plugins { id 'java' }")
        assertEquals(Triple(0, "", ""), prepare("./gradlew test"))
        android("android")
        val (status, _, message) = prepare()
        assertEquals(1, status)
        assertTrue(message, message.contains("no Android SDK was found"))
        assertEquals(Triple(0, "", ""), prepare("make test"))
        assertEquals(Triple(0, "", ""), prepare("(cd missing && ./gradlew test)"))
    }
}
