package ai.antigem.data.agent.openhands

import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Turns an OpenHands event list into the shared chat UI's messages. Actions
 * become tool cards, their observations fill in the result, and messages become
 * chat bubbles — the same shape the other agents produce.
 */
object OpenHandsTranscript {

    fun messages(conversationId: String, events: List<OpenHandsEvent>): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        val tools = mutableMapOf<String, ToolCall>()

        for (event in events) {
            when (event.kind) {
                "MessageEvent" -> textOf(event)?.takeIf { it.isNotBlank() }?.let { text ->
                    val role = if (event.source == "user") MessageRole.USER else MessageRole.ASSISTANT
                    if (role == MessageRole.USER && out.lastOrNull()?.role == MessageRole.USER &&
                        out.lastOrNull()?.content == text
                    ) {
                        return@let
                    }
                    out += ChatMessage(
                        id = event.id.ifBlank { "$conversationId-${out.size}" },
                        conversationId = conversationId,
                        role = role,
                        content = text,
                    )
                }

                "ActionEvent" -> {
                    val call = actionOf(event) ?: continue
                    tools[event.toolCallId ?: event.id] = call
                    out += ChatMessage(
                        id = "tool-${event.id}",
                        conversationId = conversationId,
                        role = MessageRole.TOOL,
                        content = "",
                        toolCalls = listOf(call),
                    )
                }

                "ObservationEvent" -> {
                    val key = event.toolCallId ?: event.actionId ?: continue
                    val call = tools[key] ?: continue
                    val updated = call.copy(
                        status = if (exitCodeOf(event)?.let { it != 0 } == true) "FAILED" else "SUCCESS",
                        output = observationText(event),
                        exitCode = exitCodeOf(event),
                    )
                    tools[key] = updated
                    val index = out.indexOfFirst { msg -> msg.toolCalls.any { it.id == updated.id } }
                    if (index >= 0) {
                        out[index] = out[index].copy(toolCalls = listOf(updated))
                    }
                }
            }
        }
        return out
    }

    private fun actionOf(event: OpenHandsEvent): ToolCall? {
        val action = event.action as? JsonObject ?: return null
        val name = event.toolName ?: "tool"
        val command = action.string("command")
            ?: action.string("path")
            ?: action.string("query")
            ?: name
        return ToolCall(
            id = event.toolCallId ?: event.id,
            name = name,
            toolType = typeOf(name),
            command = command,
            status = "RUNNING",
        )
    }

    private fun typeOf(name: String): ToolType = when {
        name.contains("terminal", ignoreCase = true) || name.contains("bash", ignoreCase = true) -> ToolType.BASH
        name.contains("file_editor", ignoreCase = true) || name.contains("edit", ignoreCase = true) -> ToolType.EDIT_FILE
        name.contains("read", ignoreCase = true) || name.contains("view", ignoreCase = true) -> ToolType.VIEW_FILE
        name.contains("grep", ignoreCase = true) -> ToolType.GREP_SEARCH
        name.contains("task", ignoreCase = true) -> ToolType.UNKNOWN
        else -> ToolType.UNKNOWN
    }

    private fun textOf(event: OpenHandsEvent): String? {
        val message = event.message as? JsonObject
            ?: event.llm_message as? JsonObject
            ?: return null
        message.string("text")?.let { return it }
        val content = message["content"] ?: return null
        return runCatching {
            (content as kotlinx.serialization.json.JsonArray)
                .mapNotNull { (it as? JsonObject)?.string("text") }
                .joinToString("\n")
                .ifBlank { null }
        }.getOrNull()
    }

    private fun observationText(event: OpenHandsEvent): String {
        val observation = event.observation as? JsonObject ?: return ""
        return observation.string("stdout")
            ?: observation.string("output")
            ?: observation.string("content")
            ?: observation.toString().take(2000)
    }

    private fun exitCodeOf(event: OpenHandsEvent): Int? {
        val observation = event.observation as? JsonObject ?: return null
        return observation["exit_code"]?.let { runCatching { it.jsonPrimitive.content.toInt() }.getOrNull() }
    }

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
}
