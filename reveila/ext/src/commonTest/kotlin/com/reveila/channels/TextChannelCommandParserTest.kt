package com.reveila.channels

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TextChannelCommandParserTest {

    @Test
    fun testParseSlashCommands() {
        val stop = TextChannelCommandParser.parseSlashCommand("/stop")
        assertNotNull(stop)
        assertEquals("stop", stop.command)
        assertEquals("", stop.args)

        val killTask = TextChannelCommandParser.parseSlashCommand("/kill daily-news")
        assertNotNull(killTask)
        assertEquals("kill", killTask.command)
        assertEquals("daily-news", killTask.args)

        val approve = TextChannelCommandParser.parseSlashCommand("/APPROVE 4821")
        assertNotNull(approve)
        assertEquals("approve", approve.command)
        assertEquals("4821", approve.args)

        val model = TextChannelCommandParser.parseSlashCommand("/model DeepSeek")
        assertNotNull(model)
        assertEquals("model", model.command)
        assertEquals("DeepSeek", model.args)

        // Normal prose is not a slash command
        assertNull(TextChannelCommandParser.parseSlashCommand("Summarize @budget.md please"))
    }

    @Test
    fun testExtractAtReferencesIgnoresEmailAddresses() {
        val tokens = TextChannelCommandParser.extractReferenceTokens(
            "Please email alice@example.com a summary of @expenses/q4.pdf and @\"Project Plan.docx\" from @notes."
        )
        assertEquals(
            listOf("expenses/q4.pdf", "Project Plan.docx", "notes"),
            tokens
        )
    }
}
