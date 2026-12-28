package de.fgna.pocketdev.ssh

import org.junit.Assert.*
import org.junit.Test

class SudoPromptParserTest {
    @Test fun shortNormalPromptAppearsWithoutNewlineOrEof() {
        val events = mutableListOf<CommandEvent>()
        val parser = SudoPromptParser(events::add)
        parser.accept("Owner password: ")
        assertEquals(listOf(CommandEvent.Output(OutputStreamKind.STDERR, "Owner password: ")), events)
    }

    @Test fun sudoMarkerWorksAtEverySplitAndDoesNotLeak() {
        val marker = SudoPromptParser.MARKER
        for (split in 0..marker.length) {
            val events = mutableListOf<CommandEvent>()
            val parser = SudoPromptParser(events::add)
            parser.accept("before " + marker.take(split))
            parser.accept(marker.drop(split) + "after ")
            parser.finish()
            assertEquals(1, events.count { it == CommandEvent.SudoPasswordRequired })
            assertEquals("before after ", events.filterIsInstance<CommandEvent.Output>().joinToString("") { it.text })
        }
    }

    @Test fun incompleteMarkerAndOrdinaryPrefixArePreserved() {
        val events = mutableListOf<CommandEvent>()
        val parser = SudoPromptParser(events::add)
        parser.accept("P")
        parser.accept("lease enter a value: ")
        parser.accept("POCKETDEV_SU")
        parser.finish()
        assertEquals("Please enter a value: POCKETDEV_SU", events.filterIsInstance<CommandEvent.Output>().joinToString("") { it.text })
        assertFalse(events.contains(CommandEvent.SudoPasswordRequired))
    }

    @Test fun repeatedPromptsAreRecognizedInOneChunk() {
        val events = mutableListOf<CommandEvent>()
        val parser = SudoPromptParser(events::add)
        parser.accept(SudoPromptParser.MARKER + "try again\n" + SudoPromptParser.MARKER)
        assertEquals(2, events.count { it == CommandEvent.SudoPasswordRequired })
        assertEquals("try again\n", events.filterIsInstance<CommandEvent.Output>().joinToString("") { it.text })
    }

    @Test fun nativeSudoPromptWorksAtEverySplitIncludingRetries() {
        val prompt = "[sudo] password for example: "
        for (split in 0..prompt.length) {
            val events = mutableListOf<CommandEvent>()
            val parser = SudoPromptParser(events::add)
            parser.accept("warning\n" + prompt.take(split))
            parser.accept(prompt.drop(split))
            assertEquals("split $split", 1, events.count { it == CommandEvent.SudoPasswordRequired })
            parser.accept("Sorry, try again.\n" + prompt)
            assertEquals(2, events.count { it == CommandEvent.SudoPasswordRequired })
            parser.finish()
            assertEquals("warning\n${prompt}Sorry, try again.\n$prompt", events.filterIsInstance<CommandEvent.Output>().joinToString("") { it.text })
        }
    }

    @Test fun sudoMessagesAndIncompleteNativePromptRemainOutput() {
        val text = "[sudo] lecture\n[sudo] password for example"
        val events = mutableListOf<CommandEvent>()
        val parser = SudoPromptParser(events::add)
        text.forEach { parser.accept(it.toString()) }
        parser.finish()
        assertEquals(text, events.filterIsInstance<CommandEvent.Output>().joinToString("") { it.text })
        assertFalse(events.contains(CommandEvent.SudoPasswordRequired))
    }

    @Test fun ordinaryOutputDoesNotRequestSudoAuthentication() {
        for (text in listOf("Password: ", "log mentions [sudo] password for example: ", "[sudo] password for example:\n")) {
            val events = mutableListOf<CommandEvent>()
            val parser = SudoPromptParser(events::add)
            parser.accept(text)
            parser.finish()
            assertEquals(listOf(CommandEvent.Output(OutputStreamKind.STDERR, text)), events)
        }
    }
}
