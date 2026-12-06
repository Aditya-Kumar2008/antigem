package ai.antigem.ui.openhands

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.openhands.OpenHandsMode
import ai.antigem.data.agent.openhands.OpenHandsPreferences
import androidx.compose.foundation.verticalScroll
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Where an OpenHands chat runs and what it runs with. Local means the agent server the bridge starts on this
 * device; Cloud means OpenHands Cloud's own sandboxes.
 */
@Composable
fun OpenHandsSettingsScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember(context) { OpenHandsPreferences(context) }
    val mode by prefs.mode.collectAsStateWithLifecycle()
    val cloudKey by prefs.cloudKey.collectAsStateWithLifecycle()
    val llmKey by prefs.llmKey.collectAsStateWithLifecycle()
    val workspace by prefs.workspace.collectAsStateWithLifecycle()

    var modelText by remember(prefs) { mutableStateOf(prefs.model.value) }
    var cloudKeyText by remember(prefs) { mutableStateOf(prefs.cloudKey.value) }
    var llmKeyText by remember(prefs) { mutableStateOf(prefs.llmKey.value) }
    var workspaceText by remember(prefs) { mutableStateOf(prefs.workspace.value) }

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Where it runs", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = mode == OpenHandsMode.LOCAL,
                onClick = { prefs.setMode(OpenHandsMode.LOCAL) },
                label = { Text("On this device") },
            )
            FilterChip(
                selected = mode == OpenHandsMode.CLOUD,
                onClick = { prefs.setMode(OpenHandsMode.CLOUD) },
                label = { Text("OpenHands Cloud") },
            )
        }

        if (mode == OpenHandsMode.LOCAL) {
            OutlinedTextField(
                value = llmKeyText,
                onValueChange = { llmKeyText = it; prefs.setLlmKey(it.trim()) },
                label = { Text("Model API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = workspaceText,
                onValueChange = { workspaceText = it; prefs.setWorkspace(it.trim()) },
                label = { Text("Workspace folder") },
                placeholder = { Text("/root/projects") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Needs Python 3.12 and `pip install openhands-agent-server` in the Ubuntu environment. " +
                    "The bridge starts the server on first use.",
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
            )
        } else {
            OutlinedTextField(
                value = cloudKeyText,
                onValueChange = { cloudKeyText = it; prefs.setCloudKey(it.trim()) },
                label = { Text("Cloud API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Cloud runs the agent in OpenHands' own sandbox. A cloud key is needed; GitHub sign-in is not wired yet.",
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
            )
        }

        OutlinedTextField(
            value = modelText,
            onValueChange = { modelText = it; prefs.setModel(it.trim()) },
            label = { Text("Model") },
            placeholder = { Text("openhands/claude-sonnet-4-5-20250929") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(4.dp))
        Text(
            if (cloudKey.isBlank() && mode == OpenHandsMode.CLOUD) "Add a cloud key to start a chat."
            else "Changes are saved as you type.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
        )
    }
}
