package ai.antigem.data.agent.claude

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Claude Code: subagent results, WebSearch links, ToolSearch, per-call usage (real shapes from a live run). */
class ClaudeP4Test {

    @Test
    fun subagentResultKeepsTheReportAndOneUsageLine() {
        val text = "  This agent's report was delivered to you as a message from \"a58c\" (its SubagentHandback call). Read it there; it is not repeated here.\n  \n" +
            "  [Harness note, not part of the agent's report: WebFetch saved no files during this run.]\n" +
            "agentId: a58c (use SendMessage with to: 'a58c', summary: '<5-10 word recap>' to continue this agent)\n" +
            "<usage>subagent_tokens: 19690\ntool_uses: 4\nduration_ms: 13198</usage>"
        assertEquals("19.7k tokens · 4 tool uses · 13.2s", ClaudeTranscript.agentResultText(text, null))
        val structured = Json.parseToJsonElement("""{"agentId":"a58c","handbackReport":{"text":"- notes.py: 30"}}""").jsonObject
        assertEquals("- notes.py: 30\n\n19.7k tokens · 4 tool uses · 13.2s", ClaudeTranscript.agentResultText(text, structured))
        // a plain report stays as it is
        assertEquals("Found 5 files.", ClaudeTranscript.agentResultText("Found 5 files.", null))
    }

    @Test
    fun webSearchLinksAsAListWithoutTheReminder() {
        val text = "Web search results for query: \"python\"\n\nLinks: [{\"title\":\"Active Python releases\",\"url\":\"https://www.python.org/downloads/\"},{\"title\":\"dup\",\"url\":\"https://www.python.org/downloads/\"},{\"title\":\"Python 3.14.0\",\"url\":\"https://python.org/downloads/release/python-3140\"}]\n\n" +
            "The latest is 3.15.\n\n\nREMINDER: You MUST include the sources above in your response to the user using markdown hyperlinks."
        val out = ClaudeTranscript.webSearchText(text)
        assertTrue(out, out.contains("Links:\n• Active Python releases: https://www.python.org/downloads/\n• Python 3.14.0: https://python.org/downloads/release/python-3140"))
        assertFalse(out.contains("REMINDER"))
        assertFalse(out.contains("[{"))
        assertTrue(out.endsWith("The latest is 3.15."))
    }

    @Test
    fun toolSearchSaysWhatItLoaded() {
        val content = Json.parseToJsonElement("""[{"type":"tool_reference","tool_name":"WebSearch"}]""")
        assertEquals("Loaded: WebSearch", ClaudeTranscript.contentText(content))
    }
}
