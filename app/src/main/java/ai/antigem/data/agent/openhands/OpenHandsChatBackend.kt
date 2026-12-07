package ai.antigem.data.agent.openhands

import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * OpenHands chats, local or cloud. Both deployments expose the same
 * conversation/event API, so one backend serves both: [prefs] picks the client
 * and everything above it (transcript, cards, streaming state) is shared.
 *
 * Local chats run on the agent server the bridge starts (`python -m
 * openhands.agent_server`); cloud chats run in an OpenHands Cloud sandbox.
 */
class OpenHandsChatBackend(
    private val application: Application,
    private val backendScope: CoroutineScope,
    private val store: ChatSessionStore,
    val prefs: OpenHandsPreferences,
) : AgentChatBackend {

    override val kind = AgentKind.OPENHANDS

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    override val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    override val currentConversation: StateFlow<Conversation?> = store.currentConversation.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    override val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _isStreaming = MutableStateFlow(false)
    override val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    override val isLoadingConversation: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    override val conversationError: StateFlow<String?> = _error.asStateFlow()

    private val _status = MutableStateFlow<OpenHandsStatus?>(null)
    /** Last answer of the deployment this chat uses (installed, running, account). */
    val status: StateFlow<OpenHandsStatus?> = _status.asStateFlow()

    private var pollJob: Job? = null

    // Model picker and chat-status surfaces ChatViewModel reads per agent. OpenHands
    // takes its model from preferences, so these stay empty/false for now.
    val availableModels = MutableStateFlow<List<ai.antigem.domain.model.AiModel>>(emptyList())
    val enabledModels: StateFlow<List<ai.antigem.domain.model.AiModel>> = availableModels.asStateFlow()
    val isRefreshingModels = MutableStateFlow(false)
    val selectedModelId: StateFlow<String> = prefs.model
    val isCurrentChatActivelyRunning: StateFlow<Boolean> = _isStreaming.asStateFlow()

    /** Loads the models the deployment offers (`/api/llm/models`). */
    fun refreshModels() {
        if (isRefreshingModels.value) return
        isRefreshingModels.value = true
        backendScope.launch {
            client().models()
                .onSuccess { ids ->
                    availableModels.value = ids.map {
                        ai.antigem.domain.model.AiModel(id = it, displayName = it.substringAfterLast('/'))
                    }
                }
                .onFailure { _error.value = it.message }
            isRefreshingModels.value = false
        }
    }

    private fun client(): OpenHandsClient =
        if (prefs.mode.value == OpenHandsMode.CLOUD) {
            OpenHandsCloudClient(apiKey = { prefs.cloudKey.value })
        } else {
            OpenHandsLocalClient()
        }

    fun start() {
        refreshStatus()
    }

    fun detach() {
        pollJob?.cancel()
        pollJob = null
    }

    fun refreshStatus() {
        backendScope.launch {
            _status.value = client().status().getOrNull()
        }
        refreshConversations()
    }

    override fun retryConnections() = refreshStatus()

    override fun onAppForegrounded() {
        refreshConversations()
        if (pollJob?.isActive != true && _isStreaming.value) {
            currentConversation.value?.let { resumePolling(it) }
        }
    }

    /**
     * The deployment's own conversation list, with each chat's phase: running,
     * waiting on a confirmation, finished or failed. Drafts that have no remote
     * id yet stay at the top.
     */
    fun refreshConversations() {
        backendScope.launch {
            client().listConversations().onSuccess { items ->
                val drafts = _conversations.value.filter { it.sessionId.isBlank() }
                val known = _conversations.value.associateBy { it.id }
                val remote = items.map { info ->
                    val phase = info.executionStatus.orEmpty().lowercase()
                    (known[info.id] ?: Conversation(
                        id = info.id,
                        sessionId = info.id,
                        agent = AgentKind.OPENHANDS,
                    )).copy(
                        title = info.title?.takeIf { it.isNotBlank() } ?: known[info.id]?.title ?: "OpenHands chat",
                        isRunning = phase in RUNNING_PHASES,
                        runStatus = info.executionStatus?.takeIf { it.isNotBlank() } ?: "IDLE",
                        notFullyIdle = phase in RUNNING_PHASES,
                    )
                }
                _conversations.value = drafts + remote
            }
        }
    }

    private companion object {
        val RUNNING_PHASES = setOf("running", "working", "starting", "waiting_for_confirmation", "pending")
    }

    override fun startNewChat() {
        detach()
        _messages.value = emptyList()
        _error.value = null
        _isStreaming.value = false
        val conversation = Conversation(
            id = UUID.randomUUID().toString(),
            title = "New Chat",
            agent = AgentKind.OPENHANDS,
        )
        store.currentConversation.value = conversation
        _conversations.value = listOf(conversation) + _conversations.value.filterNot { it.id == conversation.id }
    }

    override fun selectConversation(id: String) {
        val conversation = _conversations.value.firstOrNull { it.id == id } ?: return
        detach()
        store.currentConversation.value = conversation
        _isLoading.value = true
        backendScope.launch {
            val remote = conversation.sessionId
            if (remote.isNotBlank()) {
                client().events(remote).onSuccess { events ->
                    _messages.value = OpenHandsTranscript.messages(conversation.id, events)
                }.onFailure { _error.value = it.message }
            }
            _isLoading.value = false
        }
    }

    override fun sendMessage(content: String) {
        val conversation = currentConversation.value ?: run { startNewChat(); currentConversation.value!! }
        val userMessage = ChatMessage(
            id = UUID.randomUUID().toString(),
            conversationId = conversation.id,
            role = MessageRole.USER,
            content = content,
        )
        _messages.value = _messages.value + userMessage
        _error.value = null
        _isStreaming.value = true

        backendScope.launch {
            val api = client()
            if (prefs.mode.value == OpenHandsMode.LOCAL) {
                api.ensureRunning().onFailure {
                    _error.value = it.message
                    _isStreaming.value = false
                    return@launch
                }
            }

            val remoteId = conversation.sessionId
            val started = if (remoteId.isBlank()) {
                api.createConversation(
                    text = content,
                    workspace = prefs.workspace.value,
                    model = prefs.model.value,
                    apiKey = prefs.llmKey.value.ifBlank { null },
                )
            } else {
                api.sendMessage(remoteId, content).map { remoteId }
            }

            started.onSuccess { id ->
                val updated = conversation.copy(sessionId = id, title = titleOf(content), updatedAt = System.currentTimeMillis())
                store.currentConversation.value = updated
                _conversations.value = _conversations.value.map { if (it.id == updated.id) updated else it }
                resumePolling(updated)
            }.onFailure {
                _error.value = it.message
                _isStreaming.value = false
            }
        }
    }

    private fun resumePolling(conversation: Conversation) {
        pollJob?.cancel()
        pollJob = backendScope.launch {
            val api = client()
            var lastSignature = ""
            var idlePolls = 0
            var ticks = 0
            while (isActive && ticks < 1200) {
                delay(1_500)
                ticks++
                val events = api.events(conversation.sessionId).getOrElse {
                    _error.value = it.message
                    break
                }
                val signature = "${events.size}:${events.lastOrNull()?.id}"
                if (signature != lastSignature) {
                    lastSignature = signature
                    idlePolls = 0
                    _messages.value = OpenHandsTranscript.messages(conversation.id, events)
                } else {
                    idlePolls++
                }
                val last = events.lastOrNull()
                val finished = last != null && last.kind == "MessageEvent" && last.source != "user" && idlePolls >= 2
                if (finished) break
            }
            _isStreaming.value = false
        }
    }

    override fun stopStreaming() {
        val conversation = currentConversation.value
        pollJob?.cancel()
        pollJob = null
        _isStreaming.value = false
        if (conversation != null && conversation.sessionId.isNotBlank()) {
            backendScope.launch { client().interrupt(conversation.sessionId) }
        }
    }

    override fun deleteConversation(id: String) {
        val conversation = _conversations.value.firstOrNull { it.id == id }
        _conversations.value = _conversations.value.filterNot { it.id == id }
        if (store.currentConversation.value?.id == id) {
            detach()
            _messages.value = emptyList()
            store.currentConversation.value = null
        }
        if (conversation != null && conversation.sessionId.isNotBlank()) {
            backendScope.launch { client().delete(conversation.sessionId) }
        }
    }

    override fun forkConversation(id: String) {
        val source = _conversations.value.firstOrNull { it.id == id } ?: return
        val copy = source.copy(
            id = UUID.randomUUID().toString(),
            sessionId = "",
            title = "${source.title} (copy)",
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        _conversations.value = listOf(copy) + _conversations.value
        store.currentConversation.value = copy
        _messages.value = if (id == source.id) _messages.value else emptyList()
    }

    fun renameConversation(id: String, title: String) {
        _conversations.value = _conversations.value.map { if (it.id == id) it.copy(title = title) else it }
        val current = store.currentConversation.value
        if (current?.id == id) store.currentConversation.value = current.copy(title = title)
    }

    fun setArchived(id: String, archived: Boolean) {
        _conversations.value = _conversations.value.map { if (it.id == id) it.copy(archived = archived) else it }
    }

    private fun titleOf(text: String): String =
        text.lineSequence().firstOrNull()?.trim()?.take(60)?.ifBlank { "OpenHands chat" } ?: "OpenHands chat"
}
