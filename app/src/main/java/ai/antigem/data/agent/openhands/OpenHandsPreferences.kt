package ai.antigem.data.agent.openhands

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where an OpenHands chat runs. */
enum class OpenHandsMode { LOCAL, CLOUD }

/**
 * App-side OpenHands options. The model key is kept here for now; the follow-up
 * moves it to the bridge's `~/.openhands` config so it never sits in app prefs.
 */
class OpenHandsPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("openhands_prefs", Context.MODE_PRIVATE)

    private val _mode = MutableStateFlow(
        if (prefs.getString(KEY_MODE, "local") == "cloud") OpenHandsMode.CLOUD else OpenHandsMode.LOCAL,
    )
    val mode: StateFlow<OpenHandsMode> = _mode.asStateFlow()

    private val _model = MutableStateFlow(prefs.getString(KEY_MODEL, "openhands/claude-sonnet-4-5-20250929") ?: "")
    val model: StateFlow<String> = _model.asStateFlow()

    private val _cloudKey = MutableStateFlow(prefs.getString(KEY_CLOUD_KEY, "") ?: "")
    val cloudKey: StateFlow<String> = _cloudKey.asStateFlow()

    private val _llmKey = MutableStateFlow(prefs.getString(KEY_LLM_KEY, "") ?: "")
    val llmKey: StateFlow<String> = _llmKey.asStateFlow()

    private val _workspace = MutableStateFlow(prefs.getString(KEY_WORKSPACE, "") ?: "")
    val workspace: StateFlow<String> = _workspace.asStateFlow()

    fun setMode(mode: OpenHandsMode) {
        prefs.edit().putString(KEY_MODE, if (mode == OpenHandsMode.CLOUD) "cloud" else "local").apply()
        _mode.value = mode
    }

    fun setModel(model: String) {
        prefs.edit().putString(KEY_MODEL, model).apply()
        _model.value = model
    }

    fun setCloudKey(key: String) {
        prefs.edit().putString(KEY_CLOUD_KEY, key).apply()
        _cloudKey.value = key
    }

    fun setLlmKey(key: String) {
        prefs.edit().putString(KEY_LLM_KEY, key).apply()
        _llmKey.value = key
    }

    fun setWorkspace(path: String) {
        prefs.edit().putString(KEY_WORKSPACE, path).apply()
        _workspace.value = path
    }

    private companion object {
        const val KEY_MODE = "mode"
        const val KEY_MODEL = "model"
        const val KEY_CLOUD_KEY = "cloud_key"
        const val KEY_LLM_KEY = "llm_key"
        const val KEY_WORKSPACE = "workspace"
    }
}
