package ai.antigem.domain.chat

import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.data.remote.core.hubws.HubProtoJson
import exa.language_server_pb.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Antigravity: step types that are not tools become System rows or cards of their kind; system message titles. */
class TrajectoryStepTypesTest {

    private fun run(vararg stepsJson: String): List<ToolCall> {
        val steps = (listOf("""{"type":"CORTEX_STEP_TYPE_USER_INPUT","status":"CORTEX_STEP_STATUS_DONE","user_input":{"query":"go"}}""") + stepsJson)
            .map { HubProtoJson.decode(Step.ADAPTER, it) }
        return TrajectoryEngine().apply { reset("conv") }.ingestStepsDirect(steps, "conv")
            .filter { it.role == MessageRole.ASSISTANT }.flatMap { it.toolCalls }
    }

    private val done = "CORTEX_STEP_STATUS_DONE"

    @Test
    fun stepTypesGetTheirOwnRowsAndCards() {
        val calls = run(
            """{"type":"CORTEX_STEP_TYPE_TASK_BOUNDARY","status":"$done","task_boundary":{"task_name":"Refactor","task_status":"In progress","task_summary":"Splitting"}}""",
            """{"type":"CORTEX_STEP_TYPE_EPHEMERAL_MESSAGE","status":"$done","ephemeral_message":{"content":"hidden"}}""",
            """{"type":"CORTEX_STEP_TYPE_COMMAND_STATUS","status":"$done","command_status":{"command_id":"cmd-7","status":"$done","combined":"42 passed","exit_code":0}}""",
            """{"type":"CORTEX_STEP_TYPE_VIEW_FILE_OUTLINE","status":"$done","view_file_outline":{"absolute_path_uri":"file:///tmp/p.kt","outline_items":["class P"]}}""",
            """{"type":"CORTEX_STEP_TYPE_FILE_CHANGE","status":"$done","file_change":{"absolute_path_uri":"file:///tmp/n.kt","file_change_type":"FILE_CHANGE_TYPE_CREATE","diff":{"unified_diff":{"lines":[{"text":"package p","type":"UNIFIED_DIFF_LINE_TYPE_INSERT"},{"text":"old","type":"UNIFIED_DIFF_LINE_TYPE_DELETE"},{"text":"same","type":"UNIFIED_DIFF_LINE_TYPE_UNCHANGED"}]}}}}""",
            """{"type":"CORTEX_STEP_TYPE_INVOKE_SUBAGENT","status":"$done","invoke_subagent":{"prompt":"find it","subagents":[{"role":"Detective"}],"results":[{"conversation_id":"child-conv"}]}}""",
            """{"type":"CORTEX_STEP_TYPE_WAIT","status":"$done","wait":{"duration_ms":5000}}"""
        )
        assertFalse(calls.any { it.output.contains("hidden") || it.command.contains("hidden") })
        val notice = calls.filter { it.toolType == ToolType.SYSTEM_NOTIFICATION }
        assertTrue(notice.any { it.command.contains("Refactor") && it.output.contains("Splitting") })
        assertTrue(notice.any { it.command.contains("5s") })
        val status = calls.single { it.name == "command_status" }
        assertEquals(ToolType.BASH, status.toolType)
        assertEquals("42 passed", status.output)
        assertEquals(0, status.exitCode)
        assertEquals(ToolType.VIEW_FILE, calls.single { it.name == "view_file_outline" }.toolType)
        val change = calls.single { it.name == "file_change" }
        assertTrue(change.createdFile)
        assertEquals("+package p\n-old\n same", change.output)
        val sub = calls.single { it.name == "invoke_subagent" }
        assertEquals("child-conv", sub.linkedConversationId)
        assertEquals("Detective", sub.command)
    }

    @Test
    fun systemMessagesNamedAfterTheirSender() {
        val calls = run(
            """{"type":"CORTEX_STEP_TYPE_SYSTEM_MESSAGE","status":"$done","system_message":{"message":"All tests passed.","agent_message":{"sender":"task-3"}}}""",
            """{"type":"CORTEX_STEP_TYPE_SYSTEM_MESSAGE","status":"$done","system_message":{"message":"The slow test is X.","agent_message":{"sender":"Detective","source_metadata":{"conversation_id":"child-conv"}}}}"""
        )
        assertTrue(calls[0].command.contains("task-3"))
        assertEquals("child-conv", calls[1].linkedConversationId)
    }
}
