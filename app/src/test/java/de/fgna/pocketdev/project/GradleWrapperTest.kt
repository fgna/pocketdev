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
}
