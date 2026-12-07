package ai.antigem.data.agent.openhands

import ai.antigem.data.preferences.AuthPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * The conversation API both OpenHands deployments speak: the local agent server
 * (through the bridge) and OpenHands Cloud (`/api/v1`). The event model is the
 * same on both sides; only the transport and the create/poll flow differ.
 */
interface OpenHandsClient {
    suspend fun status(): Result<OpenHandsStatus>
    suspend fun ensureRunning(): Result<Unit>
    suspend fun listConversations(limit: Int = 30): Result<List<OpenHandsConversationInfo>>
    suspend fun createConversation(text: String, workspace: String, model: String, apiKey: String?): Result<String>
    suspend fun sendMessage(conversationId: String, text: String): Result<Unit>
    suspend fun events(conversationId: String, limit: Int = 100): Result<List<OpenHandsEvent>>
    suspend fun interrupt(conversationId: String): Result<Unit>
    suspend fun delete(conversationId: String): Result<Unit>

    /** Model ids the deployment offers (`/api/llm/models`). */
    suspend fun models(): Result<List<String>>
    /** The deployment's settings document (`/api/settings`). */
    suspend fun settings(): Result<JsonObject>
    suspend fun patchSettings(patch: JsonObject): Result<Unit>
    suspend fun health(): Result<OpenHandsHealth>
    /** Names of the stored secrets (`/api/settings/secrets`). */
    suspend fun secrets(): Result<List<String>>
    suspend fun putSecret(name: String, value: String): Result<Unit>
    /** Skills installed in the agent server (`/api/skills/installed`). */
    suspend fun skills(): Result<List<String>>
    /** Plugins installed in the agent server (`/api/plugins/installed`). */
    suspend fun plugins(): Result<List<String>>
    /** The cloud account behind the key, or the local server's own details. */
    suspend fun account(): Result<OpenHandsAccountInfo>
    /** Names of the MCP servers configured in the deployment's settings. */
    suspend fun mcpServers(): Result<List<String>>
    suspend fun addMcpServer(name: String, command: String, args: List<String>): Result<Unit>
    suspend fun removeMcpServer(name: String): Result<Unit>
}

private val http: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
}

private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

/** Local agent server, reached through the bridge's `/api/openhands` proxy. */
class OpenHandsLocalClient(
    private val bridgeUrl: () -> String = { AuthPreferences.currentBridgeHttpUrl },
) : OpenHandsClient {

    private fun url(path: String) = bridgeUrl().trimEnd('/') + "/api/openhands" + path

    override suspend fun status(): Result<OpenHandsStatus> = runCatching {
        OpenHandsJson.decodeFromString<OpenHandsStatus>(get(url("/status")))
    }

    override suspend fun ensureRunning(): Result<Unit> = runCatching {
        val body = post(url("/start"), "{}")
        val simple = OpenHandsJson.decodeFromString<BridgeSimple>(body)
        if (!simple.success) error(simple.error ?: "The OpenHands agent server did not start")
    }

    override suspend fun listConversations(limit: Int): Result<List<OpenHandsConversationInfo>> = runCatching {
        val page = OpenHandsJson.decodeFromString<OpenHandsConversationPage>(
            get(url("/conversations/search?limit=$limit")),
        )
        page.items
    }

    override suspend fun createConversation(text: String, workspace: String, model: String, apiKey: String?): Result<String> = runCatching {
        val request = StartConversationRequest(
            agent = AgentSpec(llm = LlmSpec(model = model, apiKey = apiKey)),
            workspace = WorkspaceSpec(workingDir = workspace),
            initialMessage = InitialMessage(content = listOf(TextContent(text = text)), run = true),
            maxIterations = 1000,
        )
        val body = post(url("/conversations"), OpenHandsJson.encodeToString(StartConversationRequest.serializer(), request))
        conversationIdOf(body)
    }

    override suspend fun sendMessage(conversationId: String, text: String): Result<Unit> = runCatching {
        val request = SendMessageRequest(content = listOf(TextContent(text = text)))
        post(url("/conversations/$conversationId/events"), OpenHandsJson.encodeToString(SendMessageRequest.serializer(), request))
        post(url("/conversations/$conversationId/run"), "{}")
        Unit
    }

    override suspend fun events(conversationId: String, limit: Int): Result<List<OpenHandsEvent>> = runCatching {
        val page = OpenHandsJson.decodeFromString<OpenHandsEventPage>(
            get(url("/conversations/$conversationId/events/search?limit=$limit&sort_order=TIMESTAMP")),
        )
        page.items
    }

    override suspend fun interrupt(conversationId: String): Result<Unit> = runCatching {
        post(url("/conversations/$conversationId/interrupt"), "{}")
        Unit
    }

    override suspend fun delete(conversationId: String): Result<Unit> = runCatching {
        deleteRequest(url("/conversations/$conversationId"))
        Unit
    }

    override suspend fun models(): Result<List<String>> = runCatching {
        val root = OpenHandsJson.parseToJsonElement(get(url("/llm/models"))).jsonObject
        (root["models"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
    }

    override suspend fun settings(): Result<JsonObject> = runCatching {
        OpenHandsJson.parseToJsonElement(get(url("/settings"))).jsonObject
    }

    override suspend fun patchSettings(patch: JsonObject): Result<Unit> = runCatching {
        patch(url("/settings"), OpenHandsJson.encodeToString(JsonObject.serializer(), patch))
        Unit
    }

    override suspend fun health(): Result<OpenHandsHealth> = runCatching {
        val root = OpenHandsJson.parseToJsonElement(get(url("/health"))).jsonObject
        OpenHandsHealth(
            ok = root["status"]?.jsonPrimitive?.content != "error",
            version = root["version"]?.jsonPrimitive?.content,
            model = null,
        )
    }

    override suspend fun secrets(): Result<List<String>> = runCatching {
        val root = OpenHandsJson.parseToJsonElement(get(url("/settings/secrets"))).jsonObject
        (root["secrets"] as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonObject)?.get("name")?.jsonPrimitive?.content
        }
    }

    override suspend fun putSecret(name: String, value: String): Result<Unit> = runCatching {
        val body = buildJsonObject {
            put("name", JsonPrimitive(name))
            put("value", JsonPrimitive(value))
        }
        put(url("/settings/secrets"), body.toString())
        Unit
    }

    override suspend fun mcpServers(): Result<List<String>> = runCatching {
        val root = OpenHandsJson.parseToJsonElement(get(url("/settings"))).jsonObject
        val agent = root["agent_settings"] as? JsonObject
        (agent?.get("mcp_config") as? JsonObject)?.keys?.toList().orEmpty()
    }

    override suspend fun addMcpServer(name: String, command: String, args: List<String>): Result<Unit> = runCatching {
        val body = buildJsonObject {
            put("command", JsonPrimitive(command))
            put("args", JsonArray(args.map { JsonPrimitive(it) }))
        }
        post(url("/settings/mcp/$name"), body.toString())
        Unit
    }

    override suspend fun removeMcpServer(name: String): Result<Unit> = runCatching {
        deleteRequest(url("/settings/mcp/$name"))
        Unit
    }

    override suspend fun account(): Result<OpenHandsAccountInfo> = runCatching {
        val root = OpenHandsJson.parseToJsonElement(get(url("/server_info"))).jsonObject
        val version = root["version"]?.jsonPrimitive?.content
        OpenHandsAccountInfo(
            label = "This device",
            detail = version?.let { "agent server $it" } ?: "agent server running",
        )
    }

    override suspend fun skills(): Result<List<String>> = runCatching {
        val root = OpenHandsJson.parseToJsonElement(get(url("/skills/installed"))).jsonObject
        (root["skills"] as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonObject)?.get("name")?.jsonPrimitive?.content
        }
    }

    override suspend fun plugins(): Result<List<String>> = runCatching {
        val root = OpenHandsJson.parseToJsonElement(get(url("/plugins/installed"))).jsonObject
        (root["plugins"] as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonObject)?.get("name")?.jsonPrimitive?.content
        }
    }
}

/**
 * OpenHands Cloud. Starting a conversation is asynchronous: the POST usually
 * returns a start task, and the conversation id arrives once the sandbox is
 * ready, so [createConversation] polls until it does.
 */
class OpenHandsCloudClient(
    private val apiKey: () -> String,
    private val baseUrl: String = "https://app.all-hands.dev",
) : OpenHandsClient {

    private fun url(path: String) = baseUrl.trimEnd('/') + "/api/v1" + path

    /** Sandbox agent-server base and key per conversation, from the app conversation record. */
    private val sandboxes = mutableMapOf<String, Pair<String, String>>()

    override suspend fun status(): Result<OpenHandsStatus> = runCatching {
        val me = get(url("/users/me"))
        val name = runCatching {
            val root = OpenHandsJson.parseToJsonElement(me).jsonObject
            (root["email"] ?: root["name"] ?: root["id"])?.jsonPrimitive?.content
        }.getOrNull()
        OpenHandsStatus(success = true, installed = true, running = true, baseUrl = name ?: baseUrl)
    }

    override suspend fun ensureRunning(): Result<Unit> = status().map { }

    override suspend fun listConversations(limit: Int): Result<List<OpenHandsConversationInfo>> = runCatching {
        val page = OpenHandsJson.decodeFromString<CloudConversationPage>(
            get(url("/app-conversations/search?limit=$limit")),
        )
        page.items.map {
            OpenHandsConversationInfo(
                id = it.id,
                title = it.title,
                executionStatus = it.executionStatus,
                updatedAt = null,
            )
        }
    }

    override suspend fun createConversation(text: String, workspace: String, model: String, apiKey: String?): Result<String> = runCatching {
        val request = CloudStartRequest(
            initialMessage = CloudInitialMessage(content = listOf(TextContent(text = text))),
            selectedRepository = workspace.takeIf { it.isNotBlank() && it.count { c -> c == '/' } == 1 },
        )
        val body = post(url("/app-conversations"), OpenHandsJson.encodeToString(CloudStartRequest.serializer(), request))
        var task = parseStartTask(body)
        var id = task.appConversationId

        var tries = 0
        while (id.isNullOrBlank() && tries < 60) {
            val state = task.status.orEmpty().uppercase()
            if (state == "ERROR" || state == "FAILED") {
                error(task.error ?: "OpenHands Cloud could not start the conversation")
            }
            delay(2_000)
            task = parseStartTask(get(url("/app-conversations/start-tasks?ids=${task.id}")))
            id = task.appConversationId
            tries++
        }
        id ?: error("OpenHands Cloud did not return a conversation id")
    }

    override suspend fun sendMessage(conversationId: String, text: String): Result<Unit> = runCatching {
        val (server, key) = sandboxOf(conversationId) ?: error(
            "This OpenHands Cloud conversation has no reachable sandbox; open it in OpenHands Cloud to continue.",
        )
        val request = SendMessageRequest(content = listOf(TextContent(text = text)))
        post(
            "$server/api/conversations/$conversationId/events",
            OpenHandsJson.encodeToString(SendMessageRequest.serializer(), request),
            mapOf("X-Session-API-Key" to key),
        )
        Unit
    }

    override suspend fun events(conversationId: String, limit: Int): Result<List<OpenHandsEvent>> = runCatching {
        val page = OpenHandsJson.decodeFromString<OpenHandsEventPage>(
            get(url("/conversation/$conversationId/events/search?limit=$limit")),
        )
        page.items
    }

    override suspend fun interrupt(conversationId: String): Result<Unit> = runCatching {
        val (server, key) = sandboxOf(conversationId) ?: error("No reachable sandbox for this conversation")
        post("$server/api/conversations/$conversationId/interrupt", "{}", mapOf("X-Session-API-Key" to key))
        Unit
    }

    override suspend fun delete(conversationId: String): Result<Unit> = runCatching {
        deleteRequest(url("/app-conversations/$conversationId"))
        Unit
    }

    /** The start-task endpoint answers with a single object or with `{items:[...]}`. */
    private fun parseStartTask(body: String): CloudStartTask {
        val root = runCatching { OpenHandsJson.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return CloudStartTask()
        val item = (root["items"] as? JsonArray)?.firstOrNull()?.jsonObject ?: root
        return CloudStartTask(
            id = item["id"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }.orEmpty(),
            appConversationId = item["app_conversation_id"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() },
            status = item["status"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() },
            error = item["error"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() },
        )
    }

    /** Resolves (and caches) the sandbox agent-server URL and session key of a conversation. */
    private suspend fun sandboxOf(conversationId: String): Pair<String, String>? {
        sandboxes[conversationId]?.let { return it }
        val body = get(url("/app-conversations?ids=$conversationId"))
        val root = runCatching { OpenHandsJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val item = (root["items"] as? kotlinx.serialization.json.JsonArray)?.firstOrNull()?.jsonObject ?: return null
        val server = item.stringOrNull("agent_server_url")
            ?: item.stringOrNull("conversation_url")?.substringBefore("/api/conversations")
            ?: return null
        val key = item.stringOrNull("session_api_key") ?: return null
        return (server to key).also { sandboxes[conversationId] = it }
    }

    private fun JsonObject.stringOrNull(name: String): String? =
        (this[name] as? JsonElement)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }

    // Cloud keeps these server-side; the app only needs the model list to offer a picker.
    override suspend fun models(): Result<List<String>> = runCatching { emptyList() }
    override suspend fun settings(): Result<JsonObject> = runCatching { JsonObject(emptyMap()) }
    override suspend fun patchSettings(patch: JsonObject): Result<Unit> = runCatching {
        error("Settings are managed in OpenHands Cloud")
    }
    override suspend fun health(): Result<OpenHandsHealth> = runCatching {
        OpenHandsHealth(ok = true, version = null, model = null)
    }
    override suspend fun secrets(): Result<List<String>> = runCatching { emptyList() }
    override suspend fun putSecret(name: String, value: String): Result<Unit> = runCatching {
        error("Secrets are managed in OpenHands Cloud")
    }
    override suspend fun mcpServers(): Result<List<String>> = runCatching { emptyList() }
    override suspend fun addMcpServer(name: String, command: String, args: List<String>): Result<Unit> = runCatching {
        error("MCP servers are managed in OpenHands Cloud")
    }
    override suspend fun removeMcpServer(name: String): Result<Unit> = runCatching {
        error("MCP servers are managed in OpenHands Cloud")
    }

    override suspend fun account(): Result<OpenHandsAccountInfo> = runCatching {
        val root = OpenHandsJson.parseToJsonElement(get(url("/users/me"))).jsonObject
        val email = root.stringOrNull("email")
        val name = root.stringOrNull("name")
        val org = root.stringOrNull("org_name") ?: root.stringOrNull("organization")
        OpenHandsAccountInfo(
            label = email ?: name ?: "OpenHands Cloud",
            detail = org,
        )
    }

    override suspend fun skills(): Result<List<String>> = runCatching { emptyList() }
    override suspend fun plugins(): Result<List<String>> = runCatching { emptyList() }
}

private suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
    val builder = Request.Builder().url(url).get()
    headers.forEach { (k, v) -> builder.header(k, v) }
    execute(builder.build())
}

private suspend fun post(url: String, body: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
    val builder = Request.Builder().url(url).post(body.toRequestBody(JSON_MEDIA))
    headers.forEach { (k, v) -> builder.header(k, v) }
    execute(builder.build())
}

private suspend fun patch(url: String, body: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
    val builder = Request.Builder().url(url).patch(body.toRequestBody(JSON_MEDIA))
    headers.forEach { (k, v) -> builder.header(k, v) }
    execute(builder.build())
}

private suspend fun put(url: String, body: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
    val builder = Request.Builder().url(url).put(body.toRequestBody(JSON_MEDIA))
    headers.forEach { (k, v) -> builder.header(k, v) }
    execute(builder.build())
}

private suspend fun deleteRequest(url: String, headers: Map<String, String> = emptyMap()): String = withContext(Dispatchers.IO) {
    val builder = Request.Builder().url(url).delete()
    headers.forEach { (k, v) -> builder.header(k, v) }
    execute(builder.build())
}

private fun execute(request: Request): String {
    http.newCall(request).execute().use { response ->
        val text = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            error("HTTP ${response.code}: ${text.take(400)}")
        }
        return text
    }
}

/** The conversation id of a create response, wherever the deployment puts it. */
private fun conversationIdOf(body: String): String {
    val root = runCatching { OpenHandsJson.parseToJsonElement(body).jsonObject }.getOrNull()
        ?: error("Empty response from the OpenHands agent server")
    return (root["id"] ?: root["conversation_id"])?.jsonPrimitive?.content
        ?: error("No conversation id in the OpenHands response")
}
