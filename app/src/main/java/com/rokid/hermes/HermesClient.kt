package com.rokid.hermes

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * WebSocket client for the Hermes ACP (Agent Client Protocol) server.
 *
 * Lifecycle:
 *  1. [connect]        → opens WebSocket, sends initialize
 *  2. Server           → initialized result
 *  3. Client           → resume_session (if saved) or new_session
 *  4. Server           → session_ready  → calls [listener.onReady]
 *  5. [sendPrompt]     → streams agent_message_chunk events back
 *  6. Server           → PromptResult   → calls [listener.onPromptDone]
 *  7. Auto-reconnects with exponential back-off on disconnect.
 *
 * All [listener] callbacks arrive on the OkHttp IO thread — marshal to main
 * thread in the listener implementation if updating UI.
 */
class HermesClient(
    private val prefs: Prefs,
    private val listener: Listener
) {
    interface Listener {
        fun onConnected()
        fun onDisconnected(reason: String)
        fun onReady(sessionId: String)
        fun onAgentChunk(content: String)
        fun onPromptDone(stopReason: String)
        fun onError(message: String)
    }

    companion object {
        private const val TAG                  = "HermesClient"
        private const val RECONNECT_DELAY_MS   = 3_000L
        private const val MAX_RECONNECT_MS     = 30_000L
        private const val PING_INTERVAL_SEC    = 20L
    }

    private val scope      = CoroutineScope(Dispatchers.IO + Job())
    private val httpClient = OkHttpClient.Builder()
        .pingInterval(PING_INTERVAL_SEC, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)   // streaming — no read timeout
        .build()

    @Volatile private var webSocket: WebSocket? = null
    private val isConnected    = AtomicBoolean(false)
    private val shouldReconnect = AtomicBoolean(false)
    private val seq            = AtomicInteger(1)
    private var reconnectDelay = RECONNECT_DELAY_MS
    @Volatile private var sessionId = ""

    // -----------------------------------------------------------------------
    // Public API
    // -----------------------------------------------------------------------

    fun connect() {
        shouldReconnect.set(true)
        reconnectDelay = RECONNECT_DELAY_MS
        sessionId = prefs.savedSessionId
        attemptConnect()
    }

    fun disconnect() {
        shouldReconnect.set(false)
        webSocket?.close(1000, "Client disconnect")
        webSocket = null
        isConnected.set(false)
    }

    fun sendPrompt(text: String) {
        if (sessionId.isEmpty()) { listener.onError("No active session"); return }
        sendRaw(HermesProtocol.buildPrompt(seq.getAndIncrement(), text, sessionId))
    }

    fun cancelPrompt() {
        if (sessionId.isEmpty()) return
        sendRaw(HermesProtocol.buildCancel(seq.getAndIncrement(), sessionId))
    }

    val connected: Boolean get() = isConnected.get()

    // -----------------------------------------------------------------------
    // Internal
    // -----------------------------------------------------------------------

    private fun attemptConnect() {
        if (!shouldReconnect.get()) return
        val url = prefs.hermesWsUrl
        Log.i(TAG, "Connecting to $url")
        val request = Request.Builder().url(url).build()
        webSocket = httpClient.newWebSocket(request, InternalListener())
    }

    private fun sendRaw(json: String): Boolean {
        val ws = webSocket
        if (ws == null || !isConnected.get()) {
            Log.w(TAG, "sendRaw: not connected — dropped: ${json.take(80)}")
            return false
        }
        Log.d(TAG, "TX: $json")
        return ws.send(json)
    }

    private fun scheduleReconnect() {
        if (!shouldReconnect.get()) return
        scope.launch {
            Log.i(TAG, "Reconnecting in ${reconnectDelay}ms")
            delay(reconnectDelay)
            reconnectDelay = minOf(reconnectDelay * 2, MAX_RECONNECT_MS)
            attemptConnect()
        }
    }

    // -----------------------------------------------------------------------
    // WebSocket listener
    // -----------------------------------------------------------------------

    private inner class InternalListener : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            Log.i(TAG, "WebSocket open — sending initialize")
            isConnected.set(true)
            reconnectDelay = RECONNECT_DELAY_MS
            listener.onConnected()
            sendRaw(HermesProtocol.buildInitialize(seq.getAndIncrement()))
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            Log.d(TAG, "RX: ${text.take(200)}")
            val msg = parseHermesMessage(text) ?: run {
                Log.w(TAG, "Unparseable message: ${text.take(120)}")
                return
            }

            when (msg) {
                is HermesMessage.Initialized -> {
                    // Step 2 → step 3: session handshake
                    val saved = sessionId
                    if (saved.isNotEmpty()) {
                        Log.i(TAG, "Resuming session $saved")
                        sendRaw(HermesProtocol.buildResumeSession(seq.getAndIncrement(), saved))
                    } else {
                        Log.i(TAG, "Creating new session")
                        sendRaw(HermesProtocol.buildNewSession(seq.getAndIncrement()))
                    }
                }

                is HermesMessage.SessionReady -> {
                    sessionId = msg.sessionId
                    prefs.savedSessionId = msg.sessionId
                    Log.i(TAG, "Session ready: ${msg.sessionId}")
                    listener.onReady(msg.sessionId)
                }

                is HermesMessage.AgentChunk -> {
                    listener.onAgentChunk(msg.content)
                }

                is HermesMessage.PromptResult -> {
                    Log.i(TAG, "Prompt done: ${msg.stopReason}")
                    listener.onPromptDone(msg.stopReason)
                }

                is HermesMessage.ErrorResponse -> {
                    Log.e(TAG, "Error ${msg.code}: ${msg.message}")
                    listener.onError(msg.message)
                    // Session invalid → request a fresh one
                    if (msg.message.contains("session", ignoreCase = true)) {
                        sessionId = ""
                        prefs.savedSessionId = ""
                        sendRaw(HermesProtocol.buildNewSession(seq.getAndIncrement()))
                    }
                }

                is HermesMessage.Unknown ->
                    Log.d(TAG, "Unknown: ${msg.raw.take(80)}")
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            Log.i(TAG, "WebSocket closed: $code $reason")
            isConnected.set(false)
            this@HermesClient.webSocket = null
            listener.onDisconnected(reason)
            scheduleReconnect()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.e(TAG, "WebSocket failure: ${t.message}")
            isConnected.set(false)
            this@HermesClient.webSocket = null
            listener.onDisconnected(t.message ?: "Connection failed")
            listener.onError(t.message ?: "Connection failed")
            scheduleReconnect()
        }
    }
}
