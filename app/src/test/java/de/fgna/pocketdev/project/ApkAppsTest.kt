package de.fgna.pocketdev.project

import de.fgna.pocketdev.workflow.ApkWorkflowScripts
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkAppsTest {
    private fun apk(module: String, variant: String = "debug", name: String = module.substringAfterLast('/')) = "$module/build/outputs/apk/$variant/$name-${variant.replace('/', '-')}.apk"
    private fun names(vararg modules: String) = ApkApps.of(modules.map { apk(it) }, "", "LightScenes").map { it.name }

    @Test fun appsAreNamedAfterTheirModules() {
        assertEquals(listOf("LightScenes", "Saugi"), names("app", "saugi"))
        assertEquals(listOf("LightScenes", "Wear"), names("android/app", "android/wear"))
        assertEquals(listOf("One", "Two"), names("apps/one/app", "apps/two/app"))
        assertEquals(listOf("a/phone", "b/phone"), names("a/phone", "b/phone"))
        assertEquals(".", ApkApps.module("build/outputs/apk/app.apk"))
        assertEquals("app", ApkApps.module("./${apk("app")}"))
        assertEquals("dist", ApkApps.module("dist/app.apk"))
    }

    @Test fun variantsAndTestsAreNoAppsOfTheirOwn() {
        val paths = listOf(apk("app"), apk("app", "release"), apk("app", "androidTest/debug"), apk("saugi"), apk("saugi", "release"))
        assertEquals(listOf(null, null), ApkApps.of(paths, "", "p").map { it.path })
        assertEquals("the same variant is meant everywhere", listOf(apk("app", "release"), apk("saugi", "release")), ApkApps.of(paths, apk("app", "release"), "p").map { it.path })
        assertEquals(apk("app"), ApkArtifactPath.select("", listOf(apk("app"), apk("app", "androidTest/debug"))))
        assertEquals("an APK that is missing now stays chosen", listOf("app", "saugi"), ApkApps.of(listOf(apk("app")), apk("saugi"), "p").map { it.module })
    }

    @Test fun aTaskOfOneModuleBuildsOnlyItsApp() {
        assertTrue(GradleWrapper.builds("./gradlew assembleDebug", apk("saugi")))
        assertTrue(GradleWrapper.builds("./gradlew test :saugi:assembleDebug", apk("saugi")))
        assertTrue(GradleWrapper.builds("(cd android && ./gradlew :app:assembleDebug)", apk("android/app")))
        assertFalse(GradleWrapper.builds("./gradlew :saugi:assembleDebug", apk("app")))
        assertFalse(GradleWrapper.builds("./gradlew saugi:assembleDebug", apk("app")))
        assertTrue(GradleWrapper.builds("./gradlew :saugi:assembleDebug :app:assembleDebug", apk("app")))
    }

    @Test fun anAppThatTheBranchDoesNotHaveIsLeftOut() {
        val root = Files.createTempDirectory("pocketdev-apps").toFile()
        try {
            fun file(path: String) = File(root, path).apply { parentFile!!.mkdirs(); writeText(path) }
            fun listed(shell: String, configured: String = ""): Set<String> {
                val process = ProcessBuilder(shell, "-c", ApkWorkflowScripts.listApks(root.path, configured)).redirectErrorStream(true).start()
                return ApkWorkflowScripts.parseApks(process.inputStream.bufferedReader().readText()).keys
            }
            val saugi = "sau gi/build/outputs/apk/debug/it's.apk"
            file(saugi); file(apk("app")); file("dist/own.apk")
            for (shell in listOf("bash", "dash")) {
                File(root, "app/build.gradle.kts").delete(); File(root, "sau gi/build.gradle.kts").delete()
                assertEquals("nothing is hidden if only leftovers exist", setOf(apk("app"), saugi), listed(shell))
                file("app/build.gradle.kts")
                assertEquals(setOf(apk("app")), listed(shell))
                assertEquals("not even if it is chosen", setOf(apk("app")), listed(shell, saugi))
                assertEquals(setOf(apk("app"), "dist/own.apk"), listed(shell, "dist/own.apk"))
                file("sau gi/build.gradle.kts")
                assertEquals(setOf(apk("app"), saugi), listed(shell, saugi))
            }
        } finally {
            root.deleteRecursively()
        }
    }
}
