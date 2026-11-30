package ai.antigem.debug

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ai.antigem.theme.GeminiTheme
import ai.antigem.ui.components.MessageBubble

/**
 * Debug builds only ("AntiGem fixtures" in the launcher): renders a saved chat with the real chat parsers and
 * [MessageBubble], to check how the app shows tool calls, errors and notices without setting up any agent.
 * Bundled samples live in assets/fixtures/<host>/; "Open file…" loads any other export (see [FixtureLoader]).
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

    fun show(name: String, read: () -> String) {
        error = null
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
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
                items(l.messages) { msg ->
                    // the chat screen draws the thought once (ChatFeedCache): a message whose content already holds the
                    // thought markers must not also pass thoughtText, or MessageBubble shows it twice
                    val shown = if (msg.content.contains("<!-- thought")) msg.copy(thoughtText = null) else msg
                    MessageBubble(message = shown, isDevModeEnabled = true)
                }
            }
        }
    }
}
