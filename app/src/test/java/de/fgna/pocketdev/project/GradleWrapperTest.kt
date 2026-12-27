package de.fgna.pocketdev.project

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GradleWrapperTest {
    private val command = "(cd android && ./gradlew test)"
    private fun locate(command: String, vararg wrappers: String) =
        GradleWrapper.locate(command, "POCKETDEV_PROJECT_EXISTS\n" + wrappers.joinToString("") { "POCKETDEV_GRADLEW:./$it\n" })

    @Test fun commandFollowsTheWrapper() {
        assertEquals("./gradlew test", locate(command, "gradlew"))
        assertEquals("(cd mobile/app && ./gradlew test)", locate(command, "mobile/app/gradlew"))
        assertEquals("(cd android && ./gradlew test --info)", locate("./gradlew test --info", "android/gradlew"))
        assertEquals("(cd './it'\"'\"'s' && ./gradlew test)", locate(command, "it's/gradlew"))
        assertEquals("./gradlew test", locate(command, "tools/gradlew", "gradlew"))
        assertEquals("(cd android && ./gradlew test)", locate("(cd app && ./gradlew test)", "ios/gradlew", "android/gradlew"))
    }

    @Test fun fittingOrUncertainCommandsStay() {
        assertEquals(command, locate(command))
        assertEquals(command, locate(command, "gradlew", "android/gradlew"))
        assertEquals("(cd ./android/ && ./gradlew test)", locate("(cd ./android/ && ./gradlew test)", "gradlew", "android/gradlew"))
        assertEquals("(cd app && ./gradlew test)", locate("(cd app && ./gradlew test)", "one/gradlew", "two/gradlew"))
    }

    @Test fun saysWhyNoFolderFits() {
        fun problem(command: String, vararg wrappers: String) =
            GradleWrapper.problem(command, wrappers.joinToString("") { "POCKETDEV_GRADLEW:./$it\n" })
        assertTrue(problem(command)!!.contains("no Gradle wrapper"))
        assertTrue(GradleWrapper.isMissing("POCKETDEV_PROJECT_EXISTS\n"))
        assertTrue(problem(command, "one/gradlew", "two/gradlew")!!.contains("one, two"))
        for (wrapper in listOf("gradlew", "android/gradlew", "mobile/app/gradlew", "it's/gradlew")) {
            assertEquals(null, problem(command, wrapper))
            assertEquals(null, problem("./gradlew test", wrapper))
        }
        assertEquals("(cd android && ./gradlew test)", locate("./gradlew test", "android/gradlew", "android/gradlew"))
    }

    @Test fun onlyTestAndBuildWithTheirUsualCommandsAreCorrected() {
        assertTrue(GradleWrapper.isDefaultAction("test", command))
        assertTrue(GradleWrapper.isDefaultAction("build", "./gradlew assembleDebug"))
        assertFalse(GradleWrapper.isDefaultAction("custom-1", command))
        assertFalse(GradleWrapper.isDefaultAction("test", "(cd wear && ./gradlew test)"))
    }

    @Test fun ownCommandsAreNeverTouched() {
        for (own in listOf("npm test", "./gradlew test && ./deploy", "cd android && ./gradlew test", "./gradlewx", "(cd android && ./gradlew test; rm x)", "./gradlew test\npwd")) {
            assertFalse(own, GradleWrapper.isPlainCommand(own))
            assertEquals(own, locate(own, "elsewhere/gradlew"))
        }
    }

    @Test fun aWrapperThatIsNotExecutableStartsWithSh() {
        fun search(folder: String) = "POCKETDEV_GRADLEW:./${folder}gradlew\nPOCKETDEV_GRADLEW_BLOCKED:./${folder}gradlew\n"
        assertEquals("(cd android && sh ./gradlew test)", GradleWrapper.locate(command, search("android/")))
        assertEquals("sh ./gradlew test", GradleWrapper.locate(command, search("")))
        // Once it is executable, the command is the usual one again.
        assertEquals(command, locate("(cd android && sh ./gradlew test)", "android/gradlew"))
        assertEquals("android/gradlew", GradleWrapper.blocked("(cd ./android/ && ./gradlew test)", search("android/")))
        assertEquals(null, GradleWrapper.blocked(command, search("other/")))
        assertEquals("android", GradleWrapper.folderOf("(cd android && sh ./gradlew test)"))
        assertEquals("gradlew", GradleWrapper.denied("./gradlew lint", 126, "bash: line 87: ./gradlew: Permission denied"))
        assertEquals(null, GradleWrapper.denied("./gradlew lint", 1, "./gradlew: Permission denied"))
        assertEquals(null, GradleWrapper.denied("make && ./gradlew lint", 126, "./gradlew: Permission denied"))
        assertEquals(null, GradleWrapper.denied("./gradlew lint", 126, "./tool: Permission denied"))
    }

    @Test fun recognizesWhichApkACommandBuilds() {
        val debug = "app/build/outputs/apk/debug/app-debug.apk"
        assertTrue(GradleWrapper.builds("./gradlew assembleDebug", debug))
        assertTrue(GradleWrapper.builds("./gradlew :app:assembleFreeDebug", "app/build/outputs/apk/free/debug/app-free-debug.apk"))
        assertFalse(GradleWrapper.builds("./gradlew assembleRelease", debug))
        assertFalse(GradleWrapper.builds("./gradlew testDebug", debug))
        assertFalse(GradleWrapper.builds("make assembleDebug", debug))
        assertFalse(GradleWrapper.builds("./gradlew assembleDebug", "dist/app.apk"))
    }
}
