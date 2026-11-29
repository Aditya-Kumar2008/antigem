package ai.antigem.data.remote.core.hubws

import com.squareup.wire.GrpcCall
import com.squareup.wire.GrpcClient
import com.squareup.wire.GrpcClientStreamingCall
import com.squareup.wire.GrpcMethod
import com.squareup.wire.GrpcServerStreamingCall
import com.squareup.wire.GrpcStreamingCall
import com.squareup.wire.MessageSink
import com.squareup.wire.MessageSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.isActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.Timeout
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sends each call over gRPC ([http]) or the hub's WebSocket ([ws]), as [HubTransport] decides at the moment the call
 * runs. In AUTO, a call that failed because gRPC is gone (or the WebSocket is) runs once more over the other one, so
 * the switch costs no failed request. The retry only happens when the first attempt never reached a handler (the hub
 * answered "no such route", or the WebSocket did not open), so nothing is done twice.
 */
internal class SwitchingGrpcClient(private val http: GrpcClient, private val ws: GrpcClient) : GrpcClient() {
    override fun <S : Any, R : Any> newCall(method: GrpcMethod<S, R>): GrpcCall<S, R> = SwitchingCall(method)
    override fun <S : Any, R : Any> newStreamingCall(method: GrpcMethod<S, R>): GrpcStreamingCall<S, R> = SwitchingStreamingCall(method)
    // not used by the generated client (rpcCallStyle = suspending); gRPC can do them
    override fun <S : Any, R : Any> newClientStreamingCall(method: GrpcMethod<S, R>): GrpcClientStreamingCall<S, R> = http.newClientStreamingCall(method)
    override fun <S : Any, R : Any> newServerStreamingCall(method: GrpcMethod<S, R>): GrpcServerStreamingCall<S, R> = http.newServerStreamingCall(method)

    private inner class SwitchingCall<S : Any, R : Any>(override val method: GrpcMethod<S, R>) : GrpcCall<S, R> {
        override val timeout: Timeout = Timeout()
        override var requestMetadata: Map<String, String> = mapOf()
        override var responseMetadata: Map<String, String>? = null
            private set

        private val executed = AtomicBoolean(false)
        @Volatile private var canceled = false
        @Volatile private var current: GrpcCall<S, R>? = null

        private fun delegate(overWebSocket: Boolean): GrpcCall<S, R> =
            (if (overWebSocket) ws else http).newCall(method).also {
                timeout.copyTo(it.timeout)
                it.requestMetadata = requestMetadata
                current = it
                if (canceled) it.cancel()
            }

        override fun cancel() { canceled = true; current?.cancel() }
        override fun isCanceled(): Boolean = canceled
        override fun isExecuted(): Boolean = executed.get()

        override suspend fun execute(request: S): R {
            check(executed.compareAndSet(false, true)) { "already executed" }
            val overWebSocket = HubTransport.useWebSocket()
            val first = delegate(overWebSocket)
            return try {
                first.execute(request).also { responseMetadata = first.responseMetadata }
            } catch (e: IOException) {
                if (canceled) throw e
                val retry = if (overWebSocket) HubTransport.retryOverHttp(e) else HubTransport.retryOverWebSocket(e)
                if (!retry) throw e
                val second = delegate(!overWebSocket)
                second.execute(request).also { responseMetadata = second.responseMetadata }
            }
        }

        override fun executeBlocking(request: S): R = runBlocking { execute(request) }

        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        override fun enqueue(request: S, callback: GrpcCall.Callback<S, R>) {
            GlobalScope.launch(Dispatchers.IO) {
                try {
                    callback.onSuccess(this@SwitchingCall, execute(request))
                } catch (e: IOException) {
                    callback.onFailure(this@SwitchingCall, e)
                } catch (e: CancellationException) {
                    callback.onFailure(this@SwitchingCall, IOException("Canceled", e))
                }
            }
        }

        override fun clone(): GrpcCall<S, R> = SwitchingCall(method).also {
            timeout.copyTo(it.timeout)
            it.requestMetadata += requestMetadata
        }
    }

    private inner class SwitchingStreamingCall<S : Any, R : Any>(override val method: GrpcMethod<S, R>) : GrpcStreamingCall<S, R> {
        override val timeout: Timeout = Timeout().apply { clearTimeout(); clearDeadline() }
        override var requestMetadata: Map<String, String> = mapOf()
        override var responseMetadata: Map<String, String>? = null
            private set

        private val executed = AtomicBoolean(false)
        @Volatile private var canceled = false
        @Volatile private var current: GrpcStreamingCall<S, R>? = null
        @Volatile private var job: Job? = null

        override fun cancel() { canceled = true; current?.cancel(); job?.cancel() }
        override fun isCanceled(): Boolean = canceled
        override fun isExecuted(): Boolean = executed.get()

        @Deprecated("Provide a scope, preferably not GlobalScope", replaceWith = ReplaceWith("executeIn(GlobalScope)", "kotlinx.coroutines.GlobalScope"))
        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        override fun execute(): Pair<SendChannel<S>, ReceiveChannel<R>> = executeIn(GlobalScope)

        override fun executeIn(scope: CoroutineScope): Pair<SendChannel<S>, ReceiveChannel<R>> {
            check(executed.compareAndSet(false, true)) { "already executed" }
            val requests = Channel<S>(1)
            val responses = Channel<R>(1)
            job = scope.launch(Dispatchers.IO) {
                val sent = ArrayList<S>(1) // replayed when the call moves to the other transport
                var overWebSocket = HubTransport.useWebSocket()
                var retried = false
                while (true) {
                    val d = (if (overWebSocket) ws else http).newStreamingCall(method).also {
                        timeout.copyTo(it.timeout)
                        it.requestMetadata = requestMetadata
                        current = it
                    }
                    val (dRequests, dResponses) = d.executeIn(this)
                    val forward = launch {
                        try {
                            for (m in sent) dRequests.send(m)
                            for (m in requests) { sent += m; dRequests.send(m) }
                        } finally {
                            dRequests.close()
                        }
                    }
                    var gotReply = false
                    val failure: Throwable? = try {
                        for (m in dResponses) { gotReply = true; responses.send(m) }
                        null
                    } catch (e: CancellationException) {
                        dResponses.cancel()
                        // the reader or the scope stopped this call; a cancelled delegate stream is just a failure
                        if (!isActive) throw e
                        IOException("stream canceled: ${e.message}", e)
                    } catch (e: Throwable) {
                        e
                    }
                    responseMetadata = d.responseMetadata
                    if (failure == null) { forward.cancel(); responses.close(); break }
                    forward.cancelAndJoin()
                    dResponses.cancel()
                    val retry = !retried && !gotReply && !canceled && failure is IOException &&
                        (if (overWebSocket) HubTransport.retryOverHttp(failure) else HubTransport.retryOverWebSocket(failure))
                    if (!retry) { responses.close(failure); break }
                    retried = true
                    overWebSocket = !overWebSocket
                }
            }
            // however the job ends, the reader is never left waiting
            job?.invokeOnCompletion { cause -> responses.close(cause?.let { IOException("stream stopped: ${it.message}", it) }) }
            responses.invokeOnClose {
                // the reader is done (asFlowSafely cancels the channel): stop the call
                job?.let { j -> if (!j.isCompleted) j.cancel() }
            }
            return requests to responses
        }

        @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
        override fun executeBlocking(): Pair<MessageSink<S>, MessageSource<R>> {
            val (send, receive) = executeIn(GlobalScope)
            val sink = object : MessageSink<S> {
                override fun write(message: S) { runBlocking { send.send(message) } }
                override fun cancel() { this@SwitchingStreamingCall.cancel() }
                override fun close() { send.close() }
            }
            val source = object : MessageSource<R> {
                override fun read(): R? = runBlocking {
                    val r = receive.receiveCatching()
                    r.exceptionOrNull()?.let { throw if (it is IOException) it else IOException(it) }
                    r.getOrNull()
                }
                override fun close() { receive.cancel() }
            }
            return sink to source
        }

        override fun clone(): GrpcStreamingCall<S, R> = SwitchingStreamingCall(method).also {
            timeout.copyTo(it.timeout)
            it.requestMetadata += requestMetadata
        }
    }
}
