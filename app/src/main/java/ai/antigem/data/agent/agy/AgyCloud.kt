package ai.antigem.data.agent.agy

import android.content.Context
import android.content.SharedPreferences
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyBridgeService
import ai.antigem.data.remote.services.AgyLanguageService
import ai.antigem.data.remote.services.executeSafely
import okhttp3.Request
import org.json.JSONObject
import exa.language_server_pb.BackendType
import exa.language_server_pb.CreateProjectRequest
import exa.language_server_pb.DeleteProjectRequest
import exa.language_server_pb.DisconnectRemotePluginRequest
import exa.language_server_pb.FetchSandboxPortRequest
import exa.language_server_pb.FetchSandboxPortResponse
import exa.language_server_pb.ListAvailableResourcesRequest
import exa.language_server_pb.ListProjectsRequest
import exa.language_server_pb.ListRemotePluginsRequest
import exa.language_server_pb.Project
import exa.language_server_pb.ReadProjectRequest
import exa.language_server_pb.RemoteAgentProxyPluginconnection_State
import exa.language_server_pb.RemoteResource
import exa.language_server_pb.Resource
import exa.language_server_pb.Resources
import exa.language_server_pb.SandboxHttpHeader
import exa.language_server_pb.UpdateProjectRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okio.ByteString.Companion.toByteString
import ai.antigem.i18n.L

/**
 * Antigravity cloud agents (what Antigravity calls Remote Agents): chats that run in a Google-managed VM with the
 * project's GitHub repos cloned in, and keep working when the phone is off. Everything goes through the agy hub, the
 * same way the Antigravity app does it (requests marked with the remote backend); the app never calls Google itself.
 *
 * Needs Google AI Pro or Ultra on a personal account. The hub refuses the VM terminal for these chats, so commands
 * are run by asking the agent; a port the agent serves can be fetched for a preview ([fetchPort]).
 */
object AgyCloud {
    private val BACKEND = BackendType.BACKEND_TYPE_REMOTE_AICODE
    const val WEB_URL = "https://antigravity.google.com/remote"
    const val AICODE_SCOPE = "https://www.googleapis.com/auth/aicode"
    private const val WARM_UP_WINDOW_MS = 70_000L

    /**
     * The biggest file a cloud chat can be sent: the hub copies each file into its temp media (SaveMediaAsArtifact)
     * and inlines that into the message, both capped at 20 MiB a file (agy 1.5.x).
     */
    const val MAX_FILE_BYTES = 20L * 1024 * 1024

    data class HubCloudDiag(
        val uptimeMs: Long = -1L,
        val authRefreshed: Boolean = false,
        val locationBlocked: Boolean = false,
        val detectedLocation: String = "",
        val scopeMissing: Boolean = false
    )

    data class CloudProject(val id: String, val name: String, val repos: List<RemoteResource>, val raw: Project)

    data class CloudPlugin(
        val id: String,
        val name: String,
        val description: String,
        val logoUrl: String,
        val connected: Boolean,
        val expired: Boolean,
        val account: String
    )

    /** GitHub is not connected to the account's cloud agents yet (the repo list needs it). */
    class GitHubNotConnected : Exception("GitHub is not connected to your Antigravity cloud agents yet.")

    private var sp: SharedPreferences? = null

    private val _projects = MutableStateFlow<List<CloudProject>>(emptyList())
    val projects: StateFlow<List<CloudProject>> = _projects.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    /** Why cloud projects could not be loaded (not signed in, not eligible, hub offline), or null. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    /** The cloud project new Antigravity chats start in; null = they run on the hub's machine (as before). */
    private val _selectedProjectId = MutableStateFlow<String?>(null)
    val selectedProjectId: StateFlow<String?> = _selectedProjectId.asStateFlow()

    /**
     * Settings → Antigravity → Cloud agents. Off (the default): the app never asks the hub for cloud projects or
     * cloud chats, and new chats run on the hub's machine.
     */
    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    /** Called when cloud agents are switched on or off: the chat list adds or drops its cloud part. */
    @Volatile var onEnabledChanged: ((Boolean) -> Unit)? = null

    @Volatile private var missingAicodeScope: Boolean = false
    @Volatile private var currentEmail: String? = null
    @Volatile private var hubOnlineAtMs: Long = 0L
    @Volatile private var lastAuthSwitchMs: Long = 0L
    @Volatile private var warmUpExhausted: Boolean = false
    @Volatile private var lastDiag: HubCloudDiag? = null

    fun hasRequiredScope(grantedScopes: List<String>): Boolean =
        grantedScopes.isEmpty() || grantedScopes.any { it.equals(AICODE_SCOPE, ignoreCase = true) }

    fun isMissingRequiredScope(grantedScopes: List<String>): Boolean =
        grantedScopes.isNotEmpty() && grantedScopes.none { it.equals(AICODE_SCOPE, ignoreCase = true) }

    fun onHubRestarting() {
        hubOnlineAtMs = System.currentTimeMillis()
        lastAuthSwitchMs = 0L
        warmUpExhausted = false
        lastDiag = null
        if (_error.value == L.agent.agyCloud.cloudAgentsStartAboutAMinute) {
            _error.value = null
        }
    }

    fun onHubOnline() {
        if (hubOnlineAtMs == 0L) {
            hubOnlineAtMs = System.currentTimeMillis()
        }
    }

    fun onSignedOut() {
        missingAicodeScope = false
        currentEmail = null
        hubOnlineAtMs = 0L
        lastAuthSwitchMs = 0L
        warmUpExhausted = false
        lastDiag = null
        select(null)
        _projects.value = emptyList()
        _error.value = null
    }

    fun init(context: Context) {
        if (sp != null) return
        val p = context.applicationContext.getSharedPreferences("agy_cloud", Context.MODE_PRIVATE)
        sp = p
        _enabled.value = p.getBoolean("enabled", false)
        // a cloud project picked earlier counts only while cloud agents are on
        _selectedProjectId.value = if (_enabled.value) p.getString("selected_project", null) else null
    }

    fun setEnabled(on: Boolean) {
        if (_enabled.value == on) return
        _enabled.value = on
        sp?.edit()?.putBoolean("enabled", on)?.apply()
        if (!on) {
            // new chats run on the hub's machine again; nothing cloud is shown
            select(null)
            _projects.value = emptyList()
            _error.value = null
        }
        onEnabledChanged?.invoke(on)
    }

    fun select(projectId: String?) {
        _selectedProjectId.value = projectId
        sp?.edit()?.apply { if (projectId == null) remove("selected_project") else putString("selected_project", projectId) }?.apply()
    }

    fun projectName(id: String?): String? = id?.let { pid -> _projects.value.firstOrNull { it.id == pid }?.name }

    /**
     * agy is signed in as [email]. Cloud projects (and the one picked for new chats) belong to an account, so when
     * another account is signed in (switched in the app, in a terminal, or while the app was closed) — or when the
     * active account re-authenticates ([forceReload]) — the previous state and errors are dropped so the caller reloads
     * cleanly. Returns true when cloud state should reload; the very first account seen on cold start is just remembered.
     */
    fun onSignedIn(
        email: String,
        grantedScopes: List<String> = emptyList(),
        forceReload: Boolean = false
    ): Boolean {
        val clean = email.trim()
        val account = clean.lowercase()
        currentEmail = clean.ifBlank { null }
        missingAicodeScope = isMissingRequiredScope(grantedScopes)
        val p = sp ?: return false
        if (account.isBlank()) return false
        val before = p.getString("account", null)
        val changed = before != account
        if (changed) p.edit().putString("account", account).apply()
        if (!forceReload && (before == null || !changed)) return false
        lastAuthSwitchMs = System.currentTimeMillis()
        warmUpExhausted = false
        lastDiag = null
        if (changed) select(null)
        _projects.value = emptyList()
        _error.value = null
        return true
    }

    // ------------------------------------------------------------------------------------------------ projects

    /**
     * The hub refuses cloud calls with FAILED_PRECONDITION ("cloud conversations are not enabled") for about a minute
     * after it starts when `enable-remote-ai` has not finished polling yet, or permanently if the token lacks `aicode`
     * scope, the network location is blocked, or the account is ineligible.
     */
    fun isWarmingUp(message: String?): Boolean {
        val m = message.orEmpty()
        return m.contains("FAILED_PRECONDITION", true) || m.contains("not enabled", true) || m.contains("Precondition", true)
    }

    private fun isNotEnabledMessage(message: String?): Boolean {
        val m = message.orEmpty()
        return isWarmingUp(m) && m.contains("not enabled", true)
    }

    private fun effectiveWindowStartMs(): Long = maxOf(hubOnlineAtMs, lastAuthSwitchMs)

    private fun isWarmUpWindowElapsed(): Boolean {
        if (warmUpExhausted) return true
        val start = effectiveWindowStartMs()
        return start > 0L && (System.currentTimeMillis() - start) >= WARM_UP_WINDOW_MS
    }

    fun shouldRetryWarmUp(message: String?): Boolean =
        isNotEnabledMessage(message) &&
            !missingAicodeScope &&
            lastDiag?.locationBlocked != true &&
            lastDiag?.scopeMissing != true &&
            !isWarmUpWindowElapsed()

    /** Called when the cloud project list loaded: the chat list may (re)start its cloud part. */
    @Volatile var onAvailable: (() -> Unit)? = null

    suspend fun refreshProjects(): Result<List<CloudProject>> = withContext(Dispatchers.IO) {
        if (!_enabled.value) return@withContext Result.success(emptyList())
        _loading.value = true
        try {
            val res = callWhenCloudReady {
                AgyLanguageService.ListProjects().executeSafely(ListProjectsRequest(backend = BACKEND))
            }
            if (!_enabled.value) return@withContext Result.success(emptyList())
            val ids = res
                .getOrElse { e -> _error.value = friendlyError(e.message); return@withContext Result.failure(e) }
                .project_ids
            val list = coroutineScope {
                ids.map { id -> async { read(id) } }.awaitAll().filterNotNull()
            }.sortedByDescending { it.raw.updated_at?.seconds ?: 0L }
            _projects.value = list
            val wasFailing = _error.value != null
            _error.value = null
            warmUpExhausted = false
            if (wasFailing || list.isNotEmpty()) onAvailable?.invoke()
            // a project deleted elsewhere is no longer where new chats start
            if (_selectedProjectId.value != null && list.none { it.id == _selectedProjectId.value }) select(null)
            Result.success(list)
        } finally {
            _loading.value = false
        }
    }

    private fun fetchHubDiagnostics(): HubCloudDiag? = runCatching {
        val url = AuthPreferences.currentBridgeHttpUrl.trimEnd('/') + "/api/agy/hub/diag?voice=0"
        AgyBridgeService.instance.fastClient.newCall(Request.Builder().url(url).get().build()).execute().use { r ->
            if (!r.isSuccessful) return@runCatching null
            val root = JSONObject(r.body?.string().orEmpty())
            val uptimeMs = root.optLong("hub_uptime_ms", -1L)
            if (uptimeMs >= 0L) {
                hubOnlineAtMs = System.currentTimeMillis() - uptimeMs
            }
            val cloud = root.optJSONObject("cloud")
            HubCloudDiag(
                uptimeMs = uptimeMs,
                authRefreshed = cloud?.optBoolean("auth_refreshed", false) ?: false,
                locationBlocked = cloud?.optBoolean("location_blocked", false) ?: false,
                detectedLocation = cloud?.optString("detected_location").orEmpty(),
                scopeMissing = cloud?.optBoolean("scope_missing", false) ?: false
            ).also { lastDiag = it }
        }
    }.getOrNull()

    /**
     * Runs [call] and, only while the hub may genuinely still be within its initial warm-up window, retries every 3s
     * when the hub returns "cloud conversations are not enabled". Stops immediately if the token is missing `aicode`
     * scope, hub diagnostics show `LOCATION_NOT_ELIGIBLE` / `ACCESS_TOKEN_SCOPE_INSUFFICIENT`, or warm-up elapsed.
     */
    private suspend fun <T> callWhenCloudReady(call: suspend () -> Result<T>): Result<T> {
        var res = call()
        if (res.isSuccess || !isNotEnabledMessage(res.exceptionOrNull()?.message) || missingAicodeScope) {
            return res
        }
        val initialDiag = fetchHubDiagnostics()
        if (initialDiag?.locationBlocked == true || initialDiag?.scopeMissing == true || isWarmUpWindowElapsed()) {
            warmUpExhausted = true
            return res
        }
        val startedAt = effectiveWindowStartMs().takeIf { it > 0L }
            ?: System.currentTimeMillis().also { hubOnlineAtMs = it }
        val deadlineMs = startedAt + WARM_UP_WINDOW_MS
        var tries = 0
        while (res.isFailure && isNotEnabledMessage(res.exceptionOrNull()?.message) &&
            _enabled.value && !missingAicodeScope && !warmUpExhausted && System.currentTimeMillis() < deadlineMs
        ) {
            kotlinx.coroutines.delay(3_000L)
            tries++
            res = call()
            if (res.isFailure && isNotEnabledMessage(res.exceptionOrNull()?.message) && tries % 5 == 0) {
                val diag = fetchHubDiagnostics()
                if (diag?.locationBlocked == true || diag?.scopeMissing == true) {
                    warmUpExhausted = true
                    return res
                }
            }
        }
        if (res.isFailure && isNotEnabledMessage(res.exceptionOrNull()?.message)) {
            fetchHubDiagnostics()
            warmUpExhausted = true
        }
        return res
    }

    private suspend fun read(id: String): CloudProject? {
        val p = AgyLanguageService.ReadProject().executeSafely(ReadProjectRequest(id = id)).getOrNull()?.project ?: return null
        return CloudProject(p.id.ifBlank { id }, p.name.ifBlank { L.agent.agyCloud.cloudProject }, repos(p), p)
    }

    private fun repos(p: Project): List<RemoteResource> =
        p.project_resources?.resources.orEmpty().mapNotNull { it.remote_resource }

    /**
     * Creates a cloud project with [repos]; returns its id. The id is made here: the hub refuses a project without one
     * ("project id "" is not a canonical lowercase UUID").
     */
    suspend fun createProject(name: String, repos: List<RemoteResource>): Result<String> = withContext(Dispatchers.IO) {
        val project = Project(
            id = java.util.UUID.randomUUID().toString().lowercase(),
            name = name.trim().ifBlank { "Cloud project" },
            backend_type = BACKEND,
            project_resources = Resources(resources = repos.map { Resource(remote_resource = it) })
        )
        callWhenCloudReady { AgyLanguageService.CreateProject().executeSafely(CreateProjectRequest(project = project, backend = BACKEND)) }
            .getOrElse { return@withContext Result.failure(Exception(friendlyError(it.message))) }
        refreshProjects()
        Result.success(project.id)
    }

    /** Replaces the project's repos (other resources, like Drive files, stay). */
    suspend fun setRepos(projectId: String, repos: List<RemoteResource>): Result<Unit> = updateProject(projectId) { p ->
        val others = p.project_resources?.resources.orEmpty().filter { it.remote_resource?.type?.startsWith("github") != true }
        p.copy(project_resources = Resources(resources = others + repos.map { Resource(remote_resource = it) }))
    }

    suspend fun rename(projectId: String, name: String): Result<Unit> = updateProject(projectId, rename = true) { it.copy(name = name.trim()) }

    private suspend fun updateProject(projectId: String, rename: Boolean = false, change: (Project) -> Project): Result<Unit> = withContext(Dispatchers.IO) {
        val current = AgyLanguageService.ReadProject().executeSafely(ReadProjectRequest(id = projectId)).getOrNull()?.project
            ?: return@withContext Result.failure(Exception("The project was not found."))
        AgyLanguageService.UpdateProject().executeSafely(UpdateProjectRequest(project = change(current), rename = rename))
            .getOrElse { return@withContext Result.failure(Exception(friendlyError(it.message))) }
        refreshProjects()
        Result.success(Unit)
    }

    /** Deletes the project with its cloud chats (in Google's cloud). */
    suspend fun deleteProject(projectId: String): Result<Unit> = withContext(Dispatchers.IO) {
        AgyLanguageService.DeleteProject().executeSafely(DeleteProjectRequest(id = projectId))
            .getOrElse { return@withContext Result.failure(Exception(friendlyError(it.message))) }
        if (_selectedProjectId.value == projectId) select(null)
        refreshProjects()
        Result.success(Unit)
    }

    // ------------------------------------------------------------------------------------------------ GitHub and plugins

    /** The GitHub repos the account connected (on antigravity.google.com); [GitHubNotConnected] before that. */
    suspend fun githubRepos(): Result<List<RemoteResource>> = withContext(Dispatchers.IO) {
        callWhenCloudReady { AgyLanguageService.ListAvailableResources().executeSafely(ListAvailableResourcesRequest(backend = BACKEND, type = "github")) }
            .map { r -> r.resources.sortedBy { it.display_name.lowercase() } }
            .recoverCatching { e ->
                val m = e.message.orEmpty()
                // "cloud conversations are not enabled" = not ready/blocked, not a missing GitHub connection
                if (!m.contains("not enabled", true) && (m.contains("FAILED_PRECONDITION", true) || m.contains("Precondition", true))) throw GitHubNotConnected()
                throw Exception(friendlyError(m))
            }
    }

    suspend fun plugins(): Result<List<CloudPlugin>> = withContext(Dispatchers.IO) {
        callWhenCloudReady { AgyLanguageService.ListRemotePlugins().executeSafely(ListRemotePluginsRequest(backend = BACKEND)) }
            .map { r ->
                r.plugins.map { p ->
                    val live = p.connections.firstOrNull { it.state == RemoteAgentProxyPluginconnection_State.REMOTEAGENTPROXYPLUGINCONNECTION_STATE_CONNECTED }
                    CloudPlugin(
                        id = p.plugin_id,
                        name = p.display_name.ifBlank { p.plugin_id },
                        description = p.description,
                        logoUrl = p.logo_uri,
                        connected = live != null,
                        expired = live == null && p.connections.any { it.state == RemoteAgentProxyPluginconnection_State.EXPIRED },
                        account = (live ?: p.connections.firstOrNull())?.account.orEmpty()
                    )
                }
            }
            .recoverCatching { throw Exception(friendlyError(it.message)) }
    }

    private fun accountChooserUrl(page: String, email: String?): String {
        val clean = email?.trim()?.takeIf { it.isNotBlank() && it != "null" } ?: return page
        return android.net.Uri.parse("https://accounts.google.com/AccountChooser").buildUpon()
            .appendQueryParameter("Email", clean)
            .appendQueryParameter("continue", page)
            .build().toString()
    }

    fun webAccountUrl(): String = accountChooserUrl(WEB_URL, currentEmail)

    /**
     * Where to connect [pluginId] (e.g. "github"), as the Antigravity app opens it: the plugin's page on
     * antigravity.google.com (the hub's `connect_uri`) through Google's account chooser with the email agy is signed in
     * with, so the browser shows the page as that account (another account gets the site's Remote Control setup
     * instead). Without a page, the service's own sign-in (`authorize_uri`), as the app falls back to.
     */
    suspend fun connectUrl(pluginId: String): Result<String> = withContext(Dispatchers.IO) {
        callWhenCloudReady { AgyLanguageService.ListRemotePlugins().executeSafely(ListRemotePluginsRequest(backend = BACKEND)) }
            .map { r ->
                val p = r.plugins.firstOrNull { it.plugin_id == pluginId } ?: error("The hub doesn't list $pluginId for cloud agents.")
                val page = p.connect_uri.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                if (page == null) {
                    p.authorize_uri.ifBlank { error("The hub gave no link to connect ${p.display_name.ifBlank { pluginId }}.") }
                } else {
                    val email = AgyLanguageService.GetUserStatus()
                        .executeSafely(exa.language_server_pb.GetUserStatusRequest(metadata = exa.language_server_pb.Metadata()))
                        .getOrNull()?.user_status?.email?.takeIf { it.isNotBlank() && it != "null" }
                        ?: currentEmail
                    accountChooserUrl(page, email)
                }
            }
            .recoverCatching { throw Exception(friendlyError(it.message)) }
    }

    suspend fun disconnectPlugin(plugin: CloudPlugin): Result<Unit> = withContext(Dispatchers.IO) {
        AgyLanguageService.DisconnectRemotePlugin()
            .executeSafely(DisconnectRemotePluginRequest(backend = BACKEND, plugin_id = plugin.id, account = plugin.account))
            .map { }
            .recoverCatching { throw Exception(friendlyError(it.message)) }
    }

    // ------------------------------------------------------------------------------------------------ preview

    /** One HTTP request to [port] inside the chat's cloud VM (for the web preview). */
    suspend fun fetchPort(
        conversationId: String,
        port: Int,
        path: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null
    ): Result<FetchSandboxPortResponse> = withContext(Dispatchers.IO) {
        AgyLanguageService.FetchSandboxPort().executeSafely(
            FetchSandboxPortRequest(
                conversation_id = conversationId,
                port = port,
                method = method,
                path = path.ifBlank { "/" },
                headers = headers.map { (k, v) -> SandboxHttpHeader(name = k, value_ = v) },
                body = body?.toByteString() ?: okio.ByteString.EMPTY
            )
        ).recoverCatching { throw Exception(friendlyError(it.message)) }
    }

    // ------------------------------------------------------------------------------------------------ errors

    /** Google's limits and refusals in plain words (the hub passes their reason codes through). */
    fun friendlyError(raw: String?): String {
        val m = raw.orEmpty()
        val diag = lastDiag
        return when {
            m.contains("ACCESS_TOKEN_SCOPE_INSUFFICIENT", true) ->
                L.agent.agyCloud.cloudAgentsMissingAicodeScope
            m.contains("LOCATION_NOT_ELIGIBLE", true) ->
                L.agent.agyCloud.cloudAgentsLocationUnavailable
            isNotEnabledMessage(m) -> when {
                missingAicodeScope || diag?.scopeMissing == true ->
                    L.agent.agyCloud.cloudAgentsMissingAicodeScope
                diag?.locationBlocked == true ->
                    diag.detectedLocation.takeIf { it.isNotBlank() }
                        ?.let { L.agent.agyCloud.cloudAgentsLocationNotEligible(it) }
                        ?: L.agent.agyCloud.cloudAgentsLocationUnavailable
                isWarmUpWindowElapsed() ->
                    L.agent.agyCloud.cloudAgentsNotEnabledForAccount
                else ->
                    L.agent.agyCloud.cloudAgentsStartAboutAMinute
            }
            m.contains("REMOTE_AGENT_AT_CAPACITY") -> L.agent.agyCloud.cloudAgentsAreBusyRightNow
            m.contains("REMOTE_AGENT_ENVIRONMENT_TIME_EXHAUSTED") -> L.agent.agyCloud.todaysCloudVmTimeIsUsed
            m.contains("REMOTE_AGENT_ENVIRONMENT_LIMIT") -> L.agent.agyCloud.tooManyCloudEnvironmentsAreRunning
            m.contains("REMOTE_AGENT_ACTIVE_CONVERSATION_LIMIT") -> L.agent.agyCloud.todaysLimitOfCloudChatsIs
            m.contains("REMOTE_AGENT_CONVERSATION_LIMIT") -> L.agent.agyCloud.theLimitOfCloudChatsIs
            m.contains("PERMISSION_DENIED", true) && m.contains("terminal", true) -> L.agent.agyCloud.theCloudVmHasNoTerminal
            m.contains("PERMISSION_DENIED", true) || m.contains("not eligible", true) ->
                L.agent.agyCloud.cloudAgentsNeedGoogleAiPro
            m.contains("unimplemented", true) -> L.agent.agyCloud.thisAgyDoesNotSupportCloud
            m.isBlank() -> L.agent.agyCloud.somethingWentWrongWithTheCloud
            else -> m.substringAfterLast("): ").ifBlank { m }.take(300)
        }
    }
}
