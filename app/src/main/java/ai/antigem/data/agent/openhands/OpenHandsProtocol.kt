package ai.antigem.data.agent.openhands

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Lenient JSON: the agent server adds fields between releases and old apps must keep working. */
val OpenHandsJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    explicitNulls = false
    encodeDefaults = true
}

/** GET /status on the bridge. */
/** Who/what the deployment says it is: a cloud account or a local server. */
data class OpenHandsAccountInfo(
    val label: String,
    val detail: String? = null,
    val signedIn: Boolean = true,
)

/** `/api/health` of the agent server. */
data class OpenHandsHealth(
    val ok: Boolean,
    val version: String? = null,
    val model: String? = null,
)

@Serializable
data class OpenHandsStatus(
    val success: Boolean = false,
    val installed: Boolean = false,
    val running: Boolean = false,
    @SerialName("base_url") val baseUrl: String = "",
    val error: String? = null,
)

/** A conversation as the agent server lists it (`GET /conversations/search`). */
@Serializable
data class OpenHandsConversationInfo(
    val id: String = "",
    val title: String? = null,
    @SerialName("execution_status") val executionStatus: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("agent_final_response") val agentFinalResponse: String? = null,
)

@Serializable
data class OpenHandsConversationPage(
    val items: List<OpenHandsConversationInfo> = emptyList(),
    @SerialName("next_page_id") val nextPageId: String? = null,
)

/**
 * One event of a conversation. Only the fields the app renders are typed; the
 * rest stay in [action], [observation] and [message] as raw JSON.
 */
@Serializable
data class OpenHandsEvent(
    val id: String = "",
    val kind: String = "",
    val source: String = "",
    val timestamp: String = "",
    @SerialName("tool_name") val toolName: String? = null,
    @SerialName("tool_call_id") val toolCallId: String? = null,
    @SerialName("action_id") val actionId: String? = null,
    val action: JsonElement? = null,
    val observation: JsonElement? = null,
    val message: JsonElement? = null,
    val llm_message: JsonElement? = null,
    val key: String? = null,
    val value: JsonElement? = null,
)

@Serializable
data class OpenHandsEventPage(
    val items: List<OpenHandsEvent> = emptyList(),
    @SerialName("next_page_id") val nextPageId: String? = null,
)

/** `POST /conversations` body (local agent server). */
@Serializable
data class StartConversationRequest(
    val agent: AgentSpec,
    val workspace: WorkspaceSpec,
    @SerialName("initial_message") val initialMessage: InitialMessage? = null,
    @SerialName("confirmation_policy") val confirmationPolicy: JsonElement? = null,
    @SerialName("max_iterations") val maxIterations: Int? = null,
)

@Serializable
data class AgentSpec(
    val kind: String = "Agent",
    val llm: LlmSpec,
    val tools: List<ToolSpec> = defaultTools(),
) {
    companion object {
        fun defaultTools() = listOf(
            ToolSpec("terminal"),
            ToolSpec("file_editor"),
            ToolSpec("task_tracker"),
        )
    }
}

@Serializable
data class LlmSpec(
    val model: String,
    @SerialName("api_key") val apiKey: String? = null,
    @SerialName("base_url") val baseUrl: String? = null,
)

@Serializable
data class ToolSpec(val name: String, val params: JsonElement? = null)

@Serializable
data class WorkspaceSpec(val kind: String = "LocalWorkspace", @SerialName("working_dir") val workingDir: String)

@Serializable
data class InitialMessage(
    val role: String = "user",
    val content: List<TextContent>,
    val run: Boolean = true,
)

@Serializable
data class TextContent(val type: String = "text", val text: String)

/** `POST /conversations/{id}/events` body: the user's next message. */
@Serializable
data class SendMessageRequest(val content: List<TextContent>)

/** `POST /api/v1/app-conversations` body (OpenHands Cloud). */
@Serializable
data class CloudStartRequest(
    @SerialName("initial_message") val initialMessage: CloudInitialMessage,
    @SerialName("selected_repository") val selectedRepository: String? = null,
    @SerialName("selected_branch") val selectedBranch: String? = null,
    val title: String? = null,
)

@Serializable
data class CloudInitialMessage(val content: List<TextContent>)

@Serializable
data class CloudStartTask(
    val id: String = "",
    @SerialName("app_conversation_id") val appConversationId: String? = null,
    val status: String? = null,
    val error: String? = null,
)

@Serializable
data class CloudConversation(
    val id: String = "",
    val title: String? = null,
    @SerialName("execution_status") val executionStatus: String? = null,
    @SerialName("sandbox_status") val sandboxStatus: String? = null,
    @SerialName("conversation_ui_url") val conversationUiUrl: String? = null,
)

@Serializable
data class CloudConversationPage(val items: List<CloudConversation> = emptyList())

@Serializable
data class BridgeSimple(val success: Boolean = false, val error: String? = null)
