package de.fgna.pocketdev.project

import org.junit.Assert.assertEquals
import org.junit.Test

class TypedCommandTest {
    @Test fun keyboardSpellingsOfParentDirectoryAreRepaired() {
        for (typed in listOf("cd..", "cd. .", "cd . .", "Cd ..", "cd ..")) {
            assertEquals("cd ..", TypedCommand.repair(typed))
            assertEquals("cd ../other && ls", TypedCommand.repair("$typed/other && ls"))
            assertEquals("cd ..\npwd", TypedCommand.repair("$typed\npwd"))
        }
    }

    @Test fun otherCommandsStayAsTyped() {
        for (typed in listOf("cd .", "cd ./app", "cd . && ls", "cd ..app", "cd ...", "cd .git", "echo cd. .", "cd", "cdx ..")) {
            assertEquals(typed, TypedCommand.repair(typed))
        }
    }
}
