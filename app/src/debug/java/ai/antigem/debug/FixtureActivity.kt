package ai.antigem.debug

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ai.antigem.theme.GeminiTheme
import ai.antigem.ui.chat.ChatFeedCache
import ai.antigem.ui.chat.ChatFeedItem
import ai.antigem.ui.chat.StepGroupPill
import ai.antigem.ui.chat.StepGroups
import ai.antigem.ui.components.ActiveContextSummaryCard
import ai.antigem.ui.components.AssistantMessageFooter
import ai.antigem.ui.components.LocalWebViewSlot
import ai.antigem.ui.components.MarkdownBlockView
import ai.antigem.ui.components.MessageBubble
import ai.antigem.ui.components.ThinkingAccordion
import ai.antigem.ui.components.UserMessageBubble
import ai.antigem.ui.components.WaveDivider

/**
 * Debug builds only ("AntiGem fixtures" in the launcher): renders a saved chat with the real chat parsers and the chat
 * screen's own feed (ChatFeedCache → the same items and composables as ChatScreen: prompts with their expansions
 * collapsed, dividers, step pills, footers), to check how the app shows tool calls, errors and notices without setting
 * up any agent. Bundled samples live in assets/fixtures/<host>/; "Open file…" loads any other export (see
 * [FixtureLoader]). Nothing here acts: approve / retry / edit buttons do nothing.
 */
class FixtureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { GeminiTheme { Surface(Modifier.fillMaxSize()) { FixtureScreen() } } }
    }
}

@Composable
private fun FixtureScreen() {
    val ctx = LocalContext.current
    val bundled = remember {
        listOf("claude", "opencode", "agy").flatMap { host ->
            (ctx.assets.list("fixtures/$host") ?: emptyArray()).sorted().map { "fixtures/$host/$it" }
        }
    }
    var loaded by remember { mutableStateOf<FixtureLoader.Loaded?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    // the chat's "Group agent steps" setting (on by default in the app; off here so every card shows at once)
    var groupSteps by remember { mutableStateOf(false) }
    val openGroups = remember { mutableStateMapOf<String, Boolean>() }

    fun show(name: String, read: () -> String) {
        error = null
        openGroups.clear()
        loaded = runCatching { FixtureLoader.load(name, read()) }
            .onFailure { error = "${it::class.simpleName}: ${it.message}" }
            .getOrNull()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) show(uri.lastPathSegment ?: "file") {
            ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item { Button(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Open file…") } }
            item {
                FilterChip(selected = groupSteps, onClick = { groupSteps = !groupSteps }, label = { Text("Group steps") })
            }
            items(bundled) { path ->
                AssistChip(
                    onClick = { show(path.substringAfter("fixtures/")) { ctx.assets.open(path).bufferedReader().use { it.readText() } } },
                    label = { Text(path.substringAfter("fixtures/")) }
                )
            }
        }
        val l = loaded
        Text(
            text = error ?: l?.let { "${it.host} · ${it.name} · ${it.note} · ${it.messages.size} message(s)" }
                ?: "Pick a bundled fixture or open a saved chat.",
            style = MaterialTheme.typography.labelMedium,
            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
        )
        if (l != null) {
            // parsed once per fixture, like the chat screen (a fresh parse each load: no items of an earlier fixture)
            val rows = remember(l) {
                ChatFeedCache.clear()
                ChatFeedCache.buildFeedItems(l.messages, "", dividers = true)
            }
            val feed = remember(rows, groupSteps, openGroups.toMap()) {
                StepGroups.apply(rows, groupSteps, 2, openGroups.keys.toSet(), l.messages)
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
                items(feed, key = { it.key }, contentType = { it.contentType }) { item -> FeedItem(item, openGroups) }
            }
        }
    }
}

/** One item of the chat feed, drawn as ChatScreen draws it (without its actions). */
@Composable
private fun FeedItem(item: ChatFeedItem, openGroups: MutableMap<String, Boolean>) {
    when (item) {
        is ChatFeedItem.Summary -> Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            ActiveContextSummaryCard(summaryText = item.message.content, onEditSummary = null, onDeleteSummary = null)
        }
        is ChatFeedItem.Divider -> WaveDivider(label = item.label)
        is ChatFeedItem.VoiceCall -> WaveDivider(label = "Voice call")
        is ChatFeedItem.JarvisEvent -> ai.antigem.ui.jarvis.JarvisEventCard(raw = item.message.content, onOpenChat = {})
        is ChatFeedItem.User -> UserMessageBubble(message = item.message, isLastUserMessage = true, isDevModeEnabled = true, canEdit = false)
        is ChatFeedItem.AssistantThinking -> Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
            ThinkingAccordion(thoughtText = item.thoughtText, durationMs = item.durationMs, isStreaming = item.isStreaming)
        }
        is ChatFeedItem.AssistantBlock -> Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
            CompositionLocalProvider(LocalWebViewSlot provides item.key) { MarkdownBlockView(block = item.block) }
        }
        is ChatFeedItem.AssistantTyping -> Unit
        is ChatFeedItem.StepGroup -> StepGroupPill(
            group = item,
            onToggle = { if (openGroups.remove(item.key) == null) openGroups[item.key] = true },
            modifier = Modifier.padding(horizontal = 16.dp)
        )
        is ChatFeedItem.AssistantFooter -> AssistantMessageFooter(message = item.message, isDevModeEnabled = true, canRetry = false)
        is ChatFeedItem.StreamingMessage -> MessageBubble(message = item.message, isDevModeEnabled = true)
    }
}
