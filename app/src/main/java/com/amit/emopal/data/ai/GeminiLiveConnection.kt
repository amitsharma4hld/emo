package com.amit.emopal.data.ai

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * One open Gemini Live WebSocket (BidiGenerateContent), opened only through
 * [GeminiClient.openLive]. Owns the raw protocol and nothing else: frames out, parsed
 * [LiveServerMessage]s in, in arrival order on [messages]. What the messages *mean* for a
 * conversation is [GeminiLiveConversationEngine]'s job.
 *
 * Why the raw protocol and not an SDK: the old engine sat on Firebase's
 * `startAudioConversation()`, which could not honour the server's `toolCallCancellation`
 * ("tool cancellation is not supported...") and left the model re-issuing the same tool call.
 * Here the cancellation is just another message the engine handles.
 */
class GeminiLiveConnection private constructor(
    /** The bare model id the server accepted (e.g. `gemini-3.8-live`). */
    val model: String
) {
    private val incoming = Channel<LiveServerMessage>(Channel.UNLIMITED)
    private val closedFlag = AtomicBoolean(false)
    private lateinit var socket: WebSocket

    val messages: ReceiveChannel<LiveServerMessage> get() = incoming

    /** Bytes queued in OkHttp but not yet on the wire. */
    val queuedBytes: Long get() = socket.queueSize()

    /** 16-bit little-endian mono PCM at 16 kHz, as the Live API expects. */
    fun sendAudio(base64Pcm: String): Boolean = send(LiveClientMessages.audio(base64Pcm))

    /** The mic is going quiet for a while (half-duplex gate, or closing). Lets the server
     *  flush its voice-activity state instead of waiting on audio that isn't coming. */
    fun sendAudioStreamEnd(): Boolean = send(LiveClientMessages.audioStreamEnd())

    fun sendText(text: String, turnComplete: Boolean): Boolean =
        send(LiveClientMessages.text(text, turnComplete))

    fun sendToolResponses(responses: List<FunctionResponsePart>): Boolean =
        send(LiveClientMessages.toolResponse(responses))

    private fun send(message: JsonObject): Boolean = !closedFlag.get() && socket.send(message.toString())

    fun close(reason: String = "client closing") {
        if (closedFlag.compareAndSet(false, true)) {
            socket.close(1000, reason.take(100))
            incoming.close()
        }
    }

    private fun onClosed(code: Int, reason: String, error: Throwable?) {
        if (closedFlag.compareAndSet(false, true)) {
            incoming.trySend(LiveServerMessage.Closed(code, reason, error))
            incoming.close()
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Connects, sends [setup], and suspends until `setupComplete` arrives. Throws if the
         * socket fails or closes first, or after [setupTimeoutMs]; the socket is closed then.
         */
        internal suspend fun connect(
            client: OkHttpClient,
            url: String,
            headers: Map<String, String>,
            model: String,
            setup: JsonObject,
            setupTimeoutMs: Long
        ): GeminiLiveConnection {
            val connection = GeminiLiveConnection(model)
            val ready = CompletableDeferred<Unit>()
            val request = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    webSocket.send(setup.toString())
                }

                override fun onMessage(webSocket: WebSocket, text: String) = handle(text)

                // Vertex sends its JSON in binary frames when not behind the proxy.
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())

                private fun handle(text: String) {
                    val parsed = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                    for (message in LiveServerMessage.parse(parsed)) {
                        if (message is LiveServerMessage.SetupComplete) ready.complete(Unit)
                        else connection.incoming.trySend(message)
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    ready.completeExceptionally(IllegalStateException("closed during setup: $code $reason"))
                    connection.onClosed(code, reason, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    ready.completeExceptionally(IllegalStateException("closed during setup: $code $reason"))
                    connection.onClosed(code, reason, null)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val detail = response?.let { " (HTTP ${it.code})" }.orEmpty()
                    // No HTTP response at all means the network, not the model: retrying another
                    // model over the same network only adds wait.
                    val error = if (response == null) LiveNetworkException("socket failed: ${t.message}", t)
                        else IllegalStateException("socket failed$detail: ${t.message}", t)
                    ready.completeExceptionally(error)
                    connection.onClosed(-1, t.message.orEmpty(), t)
                }
            }
            connection.socket = client.newWebSocket(request, listener)
            val ok = try {
                withTimeoutOrNull(setupTimeoutMs) { ready.await() } != null
            } catch (e: Exception) {
                connection.close("setup failed")
                throw e
            }
            if (!ok) {
                connection.close("setup timed out")
                throw LiveNetworkException("no setupComplete within ${setupTimeoutMs}ms")
            }
            return connection
        }
    }
}

/** Setup never got an answer: the network (or the proxy) is down, whichever model is asked. */
class LiveNetworkException(message: String, cause: Throwable? = null) : java.io.IOException(message, cause)

/** Client → server frames, as plain JSON (camelCase, which both Vertex and the Developer API accept). */
internal object LiveClientMessages {
    fun audio(base64Pcm: String) = buildJsonObject {
        put("realtimeInput", buildJsonObject {
            put("audio", buildJsonObject {
                put("mimeType", "audio/pcm;rate=16000")
                put("data", base64Pcm)
            })
        })
    }

    fun audioStreamEnd() = buildJsonObject {
        put("realtimeInput", buildJsonObject { put("audioStreamEnd", true) })
    }

    fun text(text: String, turnComplete: Boolean) = buildJsonObject {
        put("clientContent", buildJsonObject {
            put("turns", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray { add(buildJsonObject { put("text", text) }) })
                })
            })
            put("turnComplete", turnComplete)
        })
    }

    fun toolResponse(responses: List<FunctionResponsePart>) = buildJsonObject {
        put("toolResponse", buildJsonObject {
            put("functionResponses", JsonArray(responses.map { it.toJson().getValue("functionResponse") }))
        })
    }
}
