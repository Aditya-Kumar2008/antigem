package ai.antigem.ui.openhands

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.data.agent.openhands.OpenHandsLocalClient
import ai.antigem.data.agent.openhands.OpenHandsMode
import ai.antigem.data.agent.openhands.OpenHandsPreferences
import ai.antigem.ui.chat.ChatViewModelHolder
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Everything OpenHands needs, as native pages: where it runs, the model it uses,
 * what it can reach (skills, plugins, MCP) and the deployment's settings document.
 * Nothing here goes through a web UI.
 */
@Composable
fun OpenHandsSettingsScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val vm = remember(context) { ChatViewModelHolder.get(context.applicationContext as Application) }
    val backend = vm.openHandsBackend
    val prefs: OpenHandsPreferences = backend.prefs
    val scope = rememberCoroutineScope()
    val json = remember { Json { prettyPrint = true } }

    val mode by prefs.mode.collectAsStateWithLifecycle()
    val status by backend.status.collectAsStateWithLifecycle()
    val models by backend.availableModels.collectAsStateWithLifecycle()
    val refreshing by backend.isRefreshingModels.collectAsStateWithLifecycle()

    var modelQuery by remember { mutableStateOf("") }
    var settingsText by remember { mutableStateOf("") }
    var settingsNote by remember { mutableStateOf<String?>(null) }
    var accountNote by remember { mutableStateOf<String?>(null) }
    var secrets by remember { mutableStateOf<List<String>>(emptyList()) }
    var mcp by remember { mutableStateOf<List<String>>(emptyList()) }
    var skills by remember { mutableStateOf<List<String>>(emptyList()) }
    var plugins by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(mode) {
        backend.refreshStatus()
        backend.refreshModels()
        if (mode == OpenHandsMode.LOCAL) {
            val client = OpenHandsLocalClient()
            skills = client.skills().getOrDefault(emptyList())
            plugins = client.plugins().getOrDefault(emptyList())
            mcp = client.mcpServers().getOrDefault(emptyList())
            settingsText = client.settings().map { json.encodeToString(JsonObject.serializer(), it) }.getOrDefault("")
        } else {
            skills = emptyList()
            plugins = emptyList()
            mcp = emptyList()
            settingsText = ""
        }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        FieldCard("Where it runs") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(mode == OpenHandsMode.LOCAL, { prefs.setMode(OpenHandsMode.LOCAL) }, label = { Text("On this device") })
                FilterChip(mode == OpenHandsMode.CLOUD, { prefs.setMode(OpenHandsMode.CLOUD) }, label = { Text("OpenHands Cloud") })
            }
            val st = status
            Text(
                when {
                    st == null -> "Not checked yet."
                    !st.installed -> "The agent server is not installed."
                    !st.running -> "Installed, not running."
                    else -> "Running"
                },
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
            )
        }

        if (mode == OpenHandsMode.LOCAL) {
            FieldCard("Credentials") {
                var llmKey by remember { mutableStateOf(prefs.llmKey.value) }
                var workspace by remember { mutableStateOf(prefs.workspace.value) }
                OutlinedTextField(
                    value = llmKey,
                    onValueChange = { llmKey = it; prefs.setLlmKey(it.trim()) },
                    label = { Text("Model API key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = workspace,
                    onValueChange = { workspace = it; prefs.setWorkspace(it.trim()) },
                    label = { Text("Workspace folder") },
                    placeholder = { Text("/root/projects") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Needs Python 3.12 and `pip install openhands-agent-server` in the Ubuntu environment.",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                )
                Button(onClick = {
                    scope.launch {
                        val client = OpenHandsLocalClient()
                        accountNote = client.account()
                            .fold({ listOfNotNull(it.label, it.detail).joinToString(" · ") }, { it.message ?: "No answer" })
                        secrets = client.secrets().getOrDefault(emptyList())
                    }
                }) { Text("Check server") }
                accountNote?.let { Text(it, fontSize = 12.sp) }
                if (secrets.isNotEmpty()) Text("Stored secrets: ${secrets.joinToString()}", fontSize = 12.sp)
            }
        } else {
            FieldCard("Account") {
                var cloudKey by remember { mutableStateOf(prefs.cloudKey.value) }
                OutlinedTextField(
                    value = cloudKey,
                    onValueChange = { cloudKey = it; prefs.setCloudKey(it.trim()) },
                    label = { Text("Cloud API key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "GitHub sign-in is not wired yet; a cloud key works today.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                )
                Button(onClick = {
                    scope.launch {
                        accountNote = ai.antigem.data.agent.openhands.OpenHandsCloudClient(
                            apiKey = { prefs.cloudKey.value },
                        ).account().fold(
                            { listOfNotNull(it.label, it.detail).joinToString(" · ") },
                            { it.message ?: "Not signed in" },
                        )
                    }
                }) { Text("Check account") }
                accountNote?.let { Text(it, fontSize = 12.sp) }
            }
        }

        FieldCard("Model") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        mode == OpenHandsMode.CLOUD -> "Cloud keeps its own model catalog; enter the id below."
                        refreshing -> "Loading the model list…"
                        else -> "${models.size} models from the deployment"
                    },
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                    modifier = Modifier.weight(1f),
                )
                if (mode == OpenHandsMode.LOCAL) {
                    if (refreshing) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Button(onClick = { backend.refreshModels() }) { Text("Refresh") }
                    }
                }
            }
            var manual by remember { mutableStateOf(prefs.model.value) }
            OutlinedTextField(
                value = manual,
                onValueChange = { manual = it; prefs.setModel(it.trim()) },
                label = { Text("Model id") },
                placeholder = { Text("openhands/claude-sonnet-4-5-20250929") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (models.isNotEmpty()) {
                OutlinedTextField(
                    value = modelQuery,
                    onValueChange = { modelQuery = it },
                    label = { Text("Find a model") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ModelChips(models.map { it.id }, modelQuery, prefs.model.value) { prefs.setModel(it) }
            }
        }

        FieldCard("Connectors") {
            Text("Skills: ${if (skills.isEmpty()) "none" else skills.joinToString()}", fontSize = 12.sp)
            Text("Plugins: ${if (plugins.isEmpty()) "none" else plugins.joinToString()}", fontSize = 12.sp)
            if (mode == OpenHandsMode.LOCAL) {
                Text("MCP servers", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                if (mcp.isEmpty()) {
                    Text("None configured.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f))
                }
                mcp.forEach { name ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        TextButton(onClick = {
                            scope.launch {
                                OpenHandsLocalClient().removeMcpServer(name).onSuccess {
                                    mcp = OpenHandsLocalClient().mcpServers().getOrDefault(emptyList())
                                }
                            }
                        }) { Text("Remove") }
                    }
                }
                var newName by remember { mutableStateOf("") }
                var newCommand by remember { mutableStateOf("") }
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = newCommand,
                    onValueChange = { newCommand = it },
                    label = { Text("Command") },
                    placeholder = { Text("npx -y @modelcontextprotocol/server-filesystem /root") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    enabled = newName.isNotBlank() && newCommand.isNotBlank(),
                    onClick = {
                        scope.launch {
                            val parts = newCommand.trim().split(" ").filter { it.isNotBlank() }
                            OpenHandsLocalClient().addMcpServer(newName.trim(), parts.first(), parts.drop(1)).onSuccess {
                                newName = ""
                                newCommand = ""
                                mcp = OpenHandsLocalClient().mcpServers().getOrDefault(emptyList())
                            }
                        }
                    },
                ) { Text("Add server") }
            } else {
                Text(
                    "MCP servers and skills live in OpenHands Cloud.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                )
            }
        }

        if (mode == OpenHandsMode.LOCAL) {
            FieldCard("Advanced") {
                Text("The deployment's settings document, as JSON.", fontSize = 12.sp)
                OutlinedTextField(
                    value = settingsText,
                    onValueChange = { settingsText = it; settingsNote = null },
                    label = { Text("Settings JSON") },
                    minLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
                settingsNote?.let { Text(it, fontSize = 12.sp) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        scope.launch {
                            val parsed = runCatching { Json.parseToJsonElement(settingsText) as JsonObject }
                            parsed.onSuccess { obj ->
                                settingsNote = OpenHandsLocalClient().patchSettings(obj)
                                    .fold({ "Saved." }, { it.message ?: "Could not save" })
                            }.onFailure { settingsNote = "Not valid JSON: ${it.message}" }
                        }
                    }) { Text("Save") }
                    Button(onClick = {
                        scope.launch {
                            OpenHandsLocalClient().settings().onSuccess {
                                settingsText = json.encodeToString(JsonObject.serializer(), it)
                                settingsNote = "Reloaded."
                            }.onFailure { settingsNote = it.message }
                        }
                    }) { Text("Reload") }
                }
            }
        }
    }
}

@Composable
private fun FieldCard(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelChips(ids: List<String>, query: String, selected: String, onSelect: (String) -> Unit) {
    val q = query.trim()
    val matches = remember(ids, q) {
        if (q.isBlank()) ids else ids.filter { it.contains(q, ignoreCase = true) }
    }
    if (matches.isEmpty()) {
        Text("No model matches.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        return
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        matches.take(40).forEach { id ->
            FilterChip(
                selected = id == selected,
                onClick = { onSelect(id) },
                label = { Text(id.substringAfterLast('/'), fontSize = 11.sp) },
            )
        }
    }
    if (matches.size > 40) {
        Text("Narrow the search to see the rest.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
    }
}
