package ai.antigem.data.agent.opencode

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** OpenCode: a background shell's result on its card, wait before running, skill text, background subagent note. */
class OpenCodeP4Test {

    private fun load(vararg items: String) = OpenCodeTranscript("ses_test").apply {
        loadHistory(items.map { Json.parseToJsonElement(it).jsonObject }, active = false)
    }.toChatMessages("ses_test").flatMap { it.toolCalls }

    @Test
    fun backgroundShellResultWaitSkillAndBackgroundSubagent() {
        val calls = load(
            """{"id":"msg_u1","type":"user","time":{"created":2000},"text":"go"}""",
            """{"id":"msg_a1","type":"assistant","time":{"created":2001,"completed":9000},"content":[""" +
                """{"type":"tool","id":"b1","name":"shell","state":{"status":"completed","input":{"command":"sleep 20 && echo done-bg"},"content":[{"type":"text","text":"started"}],"metadata":{"shellID":"sh_7","status":"running"}},"time":{"created":2100,"ran":4600,"completed":4700}},""" +
                """{"type":"tool","id":"sk1","name":"skill","state":{"status":"completed","input":{"id":"image-forensics"},"content":[{"type":"text","text":"<skill_content name=\"image-forensics\">\n# Skill: image-forensics\nUse it.\n</skill_content>"}]}},""" +
                """{"type":"tool","id":"sa1","name":"subagent","state":{"status":"completed","input":{"description":"Count lines"},"content":[{"type":"text","text":"The subagent is working in the background (sessionID: ses_child1). You will receive a message.\nDO NOT sleep, poll, proactively check on its progress."}],"metadata":{"sessionID":"ses_child1","status":"running"}}}""" +
                """]}""",
            """{"id":"msg_syn1","type":"synthetic","time":{"created":30000},"description":"sleep 20","metadata":{"source":"shell","shellID":"sh_7","state":"completed","exit":0},"text":"<background-result kind=\"shell\" id=\"sh_7\" state=\"completed\">\ndone-bg\n</background-result>"}"""
        )
        val shell = calls.single { it.name == "shell" }
        assertTrue(shell.output, shell.output.contains("Ran in the background (shell sh_7)"))
        assertFalse(shell.output.contains("Still running"))
        assertTrue(shell.output, shell.output.endsWith("── Result when the shell ended ──\nExit code 0\ndone-bg"))
        assertTrue(shell.output, shell.output.startsWith("Waited 2.5s before it ran"))
        assertEquals("# Skill: image-forensics\nUse it.", calls.single { it.name == "skill" }.output)
        val sub = calls.single { it.name == "subagent" }
        assertTrue(sub.output, sub.output.startsWith("Running in the background (ses_child1)"))
        assertFalse(sub.output.contains("DO NOT"))
    }
}
