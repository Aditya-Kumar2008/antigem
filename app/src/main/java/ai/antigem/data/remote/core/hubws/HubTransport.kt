package ai.antigem.data.remote.core.hubws

import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.core.AgyCsrfManager
import ai.antigem.data.remote.core.AgyOkHttpClient
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.squareup.wire.GrpcClient
import com.squareup.wire.GrpcException
import com.squareup.wire.GrpcMethod
import com.squareup.wire.GrpcStatus
import exa.language_server_pb.HeartbeatRequest
import exa.language_server_pb.HeartbeatResponse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest

/**
 * Which transport the app uses to talk to the Antigravity hub: gRPC over HTTP/2 (what it always used), or the hub's
 * WebSocket (`/connect-websocket`, what the hub's own web UI uses since agy 1.5.19). Google may drop the HTTP gRPC
 * routes one day; this keeps the app working when that happens, with nothing above AgyLanguageService changing.
 *
 * Modes (stored; Settings → Antigravity → Account & CLI → WebSocket connection: off = AUTO, on = WEBSOCKET):
 *  - AUTO (default): gRPC while it works. When the hub answers RPC paths like a server without them (its web page,
 *    404 / 405 / 415 / 501, UNIMPLEMENTED) AND a Heartbeat over HTTP fails the same way AND a Heartbeat over the
 *    WebSocket works, the app switches to the WebSocket for this hub and retries the failed call there once. Normal
 *    failures (hub down, CSRF, network) never switch. The decision is kept per hub (address + its token, which is new
 *    every time the hub starts, + agy version) and dropped when the hub restarts or its version changes. On the
 *    WebSocket, a hub that no longer has it (upgrade answered 404) switches back to gRPC when gRPC works.
 *  - HTTP2: gRPC only (exactly the old behaviour; not offered in the UI).
 *  - WEBSOCKET: the WebSocket only (to try it early; or the default once it is the only way).
 */
object HubTransport {
    private const val TAG = "HubTransport"
    private const val PREFS = "agy_hub_transport"
    private const val KEY_MODE = "mode"
    private const val KEY_WS_HUB = "auto_ws_hub"
    private const val KEY_WS_ID = "auto_ws_hub_id"
    private const val KEY_WS_VERSION = "auto_ws_agy_version"
    private const val KEY_WS_REASON = "auto_ws_reason"
    private const val NEGATIVE_PROBE_MS = 20_000L
    private const val PROBE_TIMEOUT_MS = 6_000L

    enum class Mode(val key: String) {
        AUTO("auto"), HTTP2("http2"), WEBSOCKET("websocket");
        companion object { fun of(key: String?): Mode = entries.firstOrNull { it.key == key } ?: AUTO }
    }

    enum class Transport { HTTP2, WEBSOCKET }

    /** What is used now and why (the WebSocket connection card shows it). */
    data class Status(val mode: Mode, val active: Transport, val reason: String, val since: Long = System.currentTimeMillis())

    private var prefs: SharedPreferences? = null

    @Volatile var mode: Mode = Mode.AUTO
        private set

    /** AUTO only: the WebSocket is in use because gRPC is gone on this hub. */
    @Volatile private var autoWebSocket = false
    @Volatile private var autoReason = ""
    @Volatile private var lastNegativeProbeAt = 0L
    @Volatile private var checkedToken: String? = null
    /** The hub run AUTO switched on (hash of its token). */
    @Volatile private var decisionHubId: String? = null
    private val probeLock = Mutex()

    private val _status = MutableStateFlow(Status(Mode.AUTO, Transport.HTTP2, "gRPC (default)"))
    val status: StateFlow<Status> = _status.asStateFlow()

    fun init(context: Context) {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        mode = Mode.of(p.getString(KEY_MODE, null))
        publish()
    }

    fun setMode(newMode: Mode) {
        mode = newMode
        prefs?.edit()?.putString(KEY_MODE, newMode.key)?.commit()
        Log.i(TAG, "mode: ${newMode.key}")
        publish()
    }

    // ---------------------------------------------------------------------------------------------------------------

    private var httpClientCache: OkHttpClient? = null
    private var wsClientCache: OkHttpClient? = null

    /** The gRPC client: AgyOkHttpClient's, plus the route-gone check. */
    private fun httpClient(): OkHttpClient = synchronized(this) {
        httpClientCache ?: AgyOkHttpClient.client.newBuilder().addInterceptor(RouteGoneInterceptor).build().also { httpClientCache = it }
    }

    /**
     * The WebSocket client: the same proxy selector, timeouts, pool and ping interval (remote hubs) as gRPC, without
     * its interceptors (they are for HTTP calls; the edge header is set on the upgrade, the token inside each call).
     */
    private fun wsClient(): OkHttpClient = synchronized(this) {
        wsClientCache ?: AgyOkHttpClient.client.newBuilder().apply {
            interceptors().clear()
            networkInterceptors().clear()
        }.build().also { wsClientCache = it }
    }

    @Volatile private var http: GrpcClient? = null
    @Volatile private var ws: WebSocketGrpcClient? = null

    /** The client AgyLanguageService uses for [hubUrl] ("http://127.0.0.1:1239"). */
    fun grpcClient(hubUrl: String): GrpcClient {
        val h = GrpcClient.Builder().client(httpClient()).baseUrl(hubUrl).build()
        val w = WebSocketGrpcClient(HubWebSocket(hubUrl, wsClient()))
        http = h
        ws = w
        return SwitchingGrpcClient(h, w)
    }

    // ---------------------------------------------------------------------------------------------------------------

    /** Whether the next call goes over the WebSocket. */
    internal fun useWebSocket(): Boolean = when (mode) {
        Mode.HTTP2 -> false
        Mode.WEBSOCKET -> true
        Mode.AUTO -> autoDecision()
    }

    /**
     * AUTO's decision for the hub run in use. Checked again only when the hub's token changes (a hub gets a new one
     * each time it starts): a restarted hub gets gRPC first again; a saved decision for this very run is taken back.
     */
    private fun autoDecision(): Boolean {
        val token = AgyCsrfManager.instance.token
        if (token.isNotBlank() && token !== checkedToken) {
            checkedToken = token
            val id = hubIdOf(token)
            if (autoWebSocket && decisionHubId != null && decisionHubId != id) {
                autoWebSocket = false
                decisionHubId = null
                Log.i(TAG, "AUTO: the hub restarted, gRPC is tried first again")
                publish()
            }
            if (!autoWebSocket) restoreDecision(id)
        }
        return autoWebSocket
    }

    /** AUTO, a gRPC call failed with [e]: true = gRPC is gone and the WebSocket works (now in use): retry there once. */
    internal suspend fun retryOverWebSocket(e: Throwable): Boolean {
        if (mode != Mode.AUTO || !isRouteGone(e)) return false
        if (autoWebSocket) return true
        return probeLock.withLock {
            if (autoWebSocket) return@withLock true
            if (System.currentTimeMillis() - lastNegativeProbeAt < NEGATIVE_PROBE_MS) return@withLock false
            val httpProbe = probe(http ?: return@withLock false)
            if (httpProbe == null || !isRouteGone(httpProbe)) {
                // gRPC itself works (only that call's method is missing), or the hub can't be reached at all
                lastNegativeProbeAt = System.currentTimeMillis()
                Log.i(TAG, "gRPC call failed (${e.message}) but Heartbeat over gRPC ${httpProbe?.let { "failed: ${it.message}" } ?: "works"}: staying on gRPC")
                return@withLock false
            }
            val wsProbe = probe(ws ?: return@withLock false)
            if (wsProbe != null && !answeredByHub(wsProbe)) {
                lastNegativeProbeAt = System.currentTimeMillis()
                Log.w(TAG, "gRPC is gone (${httpProbe.message}) but the WebSocket fails too (${wsProbe.message}): staying")
                return@withLock false
            }
            switchAuto(true, "gRPC routes are gone (${describeGone(httpProbe)}); the WebSocket works")
            true
        }
    }

    /** AUTO on the WebSocket, a call failed with [e]: true = this hub has no WebSocket (anymore) and gRPC works. */
    internal suspend fun retryOverHttp(e: Throwable): Boolean {
        if (mode != Mode.AUTO || !autoWebSocket) return false
        // 2xx instead of 101: something else (the hub's web page) answered the WebSocket address
        if (e !is HubWebSocket.UpgradeFailedException || (e.httpCode !in 200..299 && e.httpCode !in setOf(400, 404, 405, 426, 501))) return false
        return probeLock.withLock {
            if (!autoWebSocket) return@withLock true
            val httpProbe = probe(http ?: return@withLock false)
            if (httpProbe != null) return@withLock false
            switchAuto(false, "the hub has no WebSocket (HTTP ${e.httpCode}) and gRPC works again")
            true
        }
    }

    /** A Heartbeat over [client]: null = it worked, else the failure. */
    private suspend fun probe(client: GrpcClient): Throwable? = try {
        withTimeout(PROBE_TIMEOUT_MS) {
            client.newCall(HEARTBEAT).execute(HeartbeatRequest())
        }
        null
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        IOException("no answer in ${PROBE_TIMEOUT_MS}ms")
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        e
    }

    private val HEARTBEAT = GrpcMethod(
        path = "/exa.language_server_pb.LanguageServerService/Heartbeat",
        requestAdapter = HeartbeatRequest.ADAPTER,
        responseAdapter = HeartbeatResponse.ADAPTER,
    )

    /** The hub answered the call itself (any status but "no such procedure" / "connection failed"): the WebSocket works. */
    private fun answeredByHub(e: Throwable): Boolean =
        e is GrpcException && e.grpcStatus != GrpcStatus.UNIMPLEMENTED && e.grpcStatus != GrpcStatus.UNAVAILABLE

    /** The failure of a hub without gRPC routes (not one that is down, rejects the token, or has a network problem). */
    private fun isRouteGone(e: Throwable): Boolean =
        e is HubRouteGoneException || (e is GrpcException && e.grpcStatus == GrpcStatus.UNIMPLEMENTED)

    private fun describeGone(e: Throwable): String = when (e) {
        is HubRouteGoneException -> "Heartbeat answered HTTP ${e.httpCode} ${e.contentType.ifBlank { "(no content type)" }}"
        is GrpcException -> "Heartbeat answered ${e.grpcStatus.name}"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun switchAuto(toWebSocket: Boolean, reason: String) {
        autoWebSocket = toWebSocket
        autoReason = reason
        decisionHubId = if (toWebSocket) hubIdOf(AgyCsrfManager.instance.token).ifEmpty { null } else null
        lastNegativeProbeAt = 0
        Log.w(TAG, "AUTO → ${if (toWebSocket) "WebSocket" else "gRPC"}: $reason")
        prefs?.edit()?.apply {
            if (toWebSocket) {
                putString(KEY_WS_HUB, AuthPreferences.currentHubUrl)
                putString(KEY_WS_ID, hubIdOf(AgyCsrfManager.instance.token))
                putString(KEY_WS_VERSION, agyVersion())
                putString(KEY_WS_REASON, reason)
            } else {
                remove(KEY_WS_HUB); remove(KEY_WS_ID); remove(KEY_WS_VERSION); remove(KEY_WS_REASON)
            }
        }?.apply()
        publish()
    }

    /**
     * AUTO's saved decision (from an earlier app run) applies while it is the same hub run: same address, same token
     * and, when known, the same agy version.
     */
    private fun restoreDecision(hubId: String): Boolean {
        val p = prefs ?: return false
        val hub = p.getString(KEY_WS_HUB, null) ?: return false
        val sameHub = hub == AuthPreferences.currentHubUrl && p.getString(KEY_WS_ID, null) == hubId
        val savedVersion = p.getString(KEY_WS_VERSION, "").orEmpty()
        val version = agyVersion()
        val sameVersion = savedVersion.isEmpty() || version.isEmpty() || savedVersion == version
        if (!sameHub || !sameVersion) {
            // the hub restarted or was updated: gRPC is tried again first
            p.edit().remove(KEY_WS_HUB).remove(KEY_WS_ID).remove(KEY_WS_VERSION).remove(KEY_WS_REASON).apply()
            return false
        }
        autoWebSocket = true
        decisionHubId = hubId
        autoReason = p.getString(KEY_WS_REASON, null) ?: "gRPC was gone on this hub"
        Log.i(TAG, "AUTO: WebSocket again for this hub run ($autoReason)")
        publish()
        return true
    }

    private fun hubIdOf(token: String): String {
        if (token.isBlank()) return ""
        val d = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
        return d.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun agyVersion(): String = runCatching { ai.antigem.data.remote.BridgeInfo.agyCli.value?.version }.getOrNull().orEmpty()

    private fun publish() {
        val ws = when (mode) { Mode.HTTP2 -> false; Mode.WEBSOCKET -> true; Mode.AUTO -> autoWebSocket }
        val reason = when (mode) {
            Mode.HTTP2 -> "gRPC only (set)"
            Mode.WEBSOCKET -> "WebSocket only (set)"
            Mode.AUTO -> if (autoWebSocket) autoReason else "gRPC works"
        }
        val prev = _status.value
        if (prev.mode != mode || prev.reason != reason || (prev.active == Transport.WEBSOCKET) != ws) {
            _status.value = Status(mode, if (ws) Transport.WEBSOCKET else Transport.HTTP2, reason)
        }
    }

    // ---------------------------------------------------------------------------------------------------------------

    /** An RPC path answered like a hub without gRPC routes (its web page, 404, 405, 415, 501) instead of gRPC. */
    class HubRouteGoneException(val path: String, val httpCode: Int, val contentType: String) :
        IOException("the hub answered $path with HTTP $httpCode ${contentType.ifBlank { "" }} instead of gRPC".trim())

    /**
     * Turns those answers into [HubRouteGoneException] (Wire would report "expected gRPC but was HTTP status=…", an
     * IOException as well: callers see the same kind of failure). Other answers pass through untouched.
     */
    private object RouteGoneInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val path = request.url.encodedPath
            if (!path.startsWith("/exa.")) return chain.proceed(request)
            val response = chain.proceed(request)
            val contentType = response.header("Content-Type").orEmpty()
            if (contentType.startsWith("application/grpc")) return response
            val gone = (response.code == 200 && contentType.startsWith("text/html")) || response.code in setOf(404, 405, 415, 501)
            if (!gone) return response
            response.close()
            throw HubRouteGoneException(path, response.code, contentType.substringBefore(';'))
        }
    }
}
