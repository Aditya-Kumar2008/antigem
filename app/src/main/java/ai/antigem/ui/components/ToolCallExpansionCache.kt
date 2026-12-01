package ai.antigem.ui.components

import androidx.compose.runtime.mutableStateMapOf
import ai.antigem.domain.model.ToolCall

/**
 * In-RAM expansion state cache for tool calls in chat.
 * Survives LazyColumn item recycling/scrolling.
 * Clears automatically when the user switches to a different conversation.
 */
object ToolCallExpansionCache {
    private var activeChatId: String? = null
    private var restored = false
    val expansionMap = mutableStateMapOf<String, Boolean>()

    fun setChat(chatId: String?) {
        if (chatId != activeChatId) {
            activeChatId = chatId
            expansionMap.clear()
            // back from a chat opened from this one (a subagent's): the cards that were open are open again
            ChatViewStash.takeTools(chatId)?.let { expansionMap.putAll(it); restored = true }
        }
    }

    fun isExpanded(toolCall: ToolCall, default: Boolean = false): Boolean {
        checkChatContext(toolCall)
        val key = getKey(toolCall)
        return expansionMap[key] ?: default
    }

    fun setExpanded(toolCall: ToolCall, expanded: Boolean) {
        checkChatContext(toolCall)
        val key = getKey(toolCall)
        expansionMap[key] = expanded
    }

    fun toggle(toolCall: ToolCall, default: Boolean = false): Boolean {
        val next = !isExpanded(toolCall, default)
        setExpanded(toolCall, next)
        return next
    }

    private fun checkChatContext(toolCall: ToolCall) {
        val convId = toolCall.trajectoryId?.takeIf { it.isNotBlank() }
        if (convId != null && activeChatId != null && convId != activeChatId) {
            activeChatId = convId
            // (a chat just put back as it was left keeps its open cards: its cards name the chat by another id)
            if (restored) restored = false else expansionMap.clear()
        }
    }

    fun getKey(toolCall: ToolCall): String {
        return if (toolCall.stepIndex != null) {
            "step_${toolCall.stepIndex}"
        } else {
            "id_${toolCall.id}"
        }
    }

    fun clear() {
        activeChatId = null
        expansionMap.clear()
    }
}

/**
 * In-RAM expansion state cache for code blocks in chat.
 * Survives LazyColumn recycling when scrolled out of view.
 * Clears automatically when switching conversations.
 */
object CodeBlockExpansionCache {
    private var activeChatId: String? = null
    val expansionMap = mutableStateMapOf<String, Boolean>()

    fun setChat(chatId: String?) {
        if (chatId != activeChatId) {
            activeChatId = chatId
            expansionMap.clear()
            ChatViewStash.takeCode(chatId)?.let { expansionMap.putAll(it) }
        }
    }

    fun isExpanded(key: String, default: Boolean = false): Boolean {
        return expansionMap[key] ?: default
    }

    fun setExpanded(key: String, expanded: Boolean) {
        expansionMap[key] = expanded
    }

    fun toggle(key: String, default: Boolean = false): Boolean {
        val next = !isExpanded(key, default)
        setExpanded(key, next)
        return next
    }

    fun clear() {
        activeChatId = null
        expansionMap.clear()
    }
}


/**
 * What was open in a chat when another chat was opened from inside it (a subagent's chat from its card): put back when
 * the user returns, so the view is exactly as it was left. Switching chats any other way still starts closed.
 */
object ChatViewStash {
    private val tools = HashMap<String, Map<String, Boolean>>()
    private val code = HashMap<String, Map<String, Boolean>>()
    private val groups = HashMap<String, Set<String>>()

    fun save(chatId: String, openGroups: Set<String>) {
        tools[chatId] = ToolCallExpansionCache.expansionMap.toMap()
        code[chatId] = CodeBlockExpansionCache.expansionMap.toMap()
        groups[chatId] = openGroups
    }

    fun takeTools(chatId: String?): Map<String, Boolean>? = chatId?.let { tools.remove(it) }
    fun takeCode(chatId: String?): Map<String, Boolean>? = chatId?.let { code.remove(it) }
    fun takeGroups(chatId: String?): Set<String>? = chatId?.let { groups.remove(it) }
}
