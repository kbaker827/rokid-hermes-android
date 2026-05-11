package com.rokid.hermes

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Foreground service that owns the full voice pipeline:
 *
 *   SpeechManager → HermesClient (ACP) → ElevenLabsClient → AudioQueuePlayer
 *
 * State is broadcast via local Intents so MainActivity can update its UI
 * without binding to the service.
 */
class HermesService : LifecycleService() {

    companion object {
        private const val TAG             = "HermesService"
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID      = "hermes_main"

        // Broadcast actions → MainActivity
        const val ACTION_STATUS_UPDATE   = "com.rokid.hermes.STATUS_UPDATE"
        const val ACTION_TRANSCRIPT      = "com.rokid.hermes.TRANSCRIPT"
        const val ACTION_RESPONSE_CHUNK  = "com.rokid.hermes.RESPONSE_CHUNK"
        const val ACTION_RESPONSE_DONE   = "com.rokid.hermes.RESPONSE_DONE"

        const val EXTRA_STATUS = "status"
        const val EXTRA_TEXT   = "text"

        // Commands from MainActivity
        const val ACTION_START_LISTENING = "com.rokid.hermes.START_LISTENING"
        const val ACTION_STOP_LISTENING  = "com.rokid.hermes.STOP_LISTENING"
    }

    private lateinit var prefs:        Prefs
    private lateinit var hermesClient: HermesClient
    private lateinit var elevenLabs:   ElevenLabsClient
    private lateinit var audioPlayer:  AudioQueuePlayer
    private lateinit var speechMgr:    SpeechManager

    private val ioScope      = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mainHandler  = Handler(Looper.getMainLooper())

    // Accumulate streaming chunks into a full response for TTS
    private val streamBuffer = StringBuilder()

    // -----------------------------------------------------------------------
    // Lifecycle
    // -----------------------------------------------------------------------

    override fun onCreate() {
        super.onCreate()
        prefs       = Prefs(this)
        elevenLabs  = ElevenLabsClient(prefs)
        audioPlayer = AudioQueuePlayer(cacheDir).also { it.start() }

        hermesClient = HermesClient(prefs, HermesListener())

        speechMgr = SpeechManager(
            context = this,
            onResult = { transcript -> handleTranscript(transcript) },
            onListeningStateChanged = { listening ->
                broadcastStatus(if (listening) "Listening…" else "Idle")
            },
            onError = { err ->
                Log.e(TAG, "Speech error: $err")
                broadcastStatus("Speech error: $err")
            }
        )

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Connecting…"))

        hermesClient.connect()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START_LISTENING -> speechMgr.startListening()
            ACTION_STOP_LISTENING  -> speechMgr.stopListening()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        speechMgr.stopListening()
        hermesClient.disconnect()
        audioPlayer.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    // -----------------------------------------------------------------------
    // Transcript → Hermes
    // -----------------------------------------------------------------------

    private fun handleTranscript(text: String) {
        broadcastIntent(ACTION_TRANSCRIPT, EXTRA_TEXT to text)
        broadcastStatus("Sending to Hermes…")

        if (!hermesClient.connected) {
            broadcastStatus("Not connected to Hermes")
            return
        }

        speechMgr.pauseForPlayback()
        streamBuffer.clear()
        hermesClient.sendPrompt(text)
    }

    // -----------------------------------------------------------------------
    // TTS pipeline
    // -----------------------------------------------------------------------

    private fun synthesizeAndPlay(text: String) {
        if (text.isBlank()) { finishPlayback(); return }

        ioScope.launch {
            val mp3 = elevenLabs.synthesize(text)
            if (mp3 != null) {
                audioPlayer.enqueue(mp3)
                val estimatedMs = ((mp3.size / 128) + 1000L).coerceAtMost(30_000L)
                kotlinx.coroutines.delay(estimatedMs)
            }
            mainHandler.post { finishPlayback() }
        }
    }

    private fun finishPlayback() {
        broadcastStatus("Idle")
        speechMgr.resumeAfterPlayback()
    }

    // -----------------------------------------------------------------------
    // Broadcast helpers
    // -----------------------------------------------------------------------

    private fun broadcastStatus(status: String) {
        updateNotification(status)
        broadcastIntent(ACTION_STATUS_UPDATE, EXTRA_STATUS to status)
    }

    private fun broadcastIntent(action: String, vararg extras: Pair<String, String>) {
        val intent = Intent(action)
        extras.forEach { (k, v) -> intent.putExtra(k, v) }
        sendBroadcast(intent)
    }

    // -----------------------------------------------------------------------
    // Notification
    // -----------------------------------------------------------------------

    private fun createNotificationChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "Hermes Assistant",
            NotificationManager.IMPORTANCE_LOW).apply {
            description = "Hermes voice assistant status"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(status: String): Notification {
        val pi = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Hermes")
            .setContentText(status)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(status: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(status))
    }

    // -----------------------------------------------------------------------
    // HermesClient.Listener
    // -----------------------------------------------------------------------

    private inner class HermesListener : HermesClient.Listener {

        override fun onConnected() =
            mainHandler.post { broadcastStatus("Connected — initializing…") }

        override fun onDisconnected(reason: String) =
            mainHandler.post { broadcastStatus("Disconnected: $reason") }

        override fun onReady(sessionId: String) = mainHandler.post {
            broadcastStatus("Ready (session ${sessionId.take(8)}…)")
            speechMgr.startListening()
        }

        override fun onAgentChunk(content: String) = mainHandler.post {
            streamBuffer.append(content)
            broadcastIntent(ACTION_RESPONSE_CHUNK, EXTRA_TEXT to content)
        }

        override fun onPromptDone(stopReason: String) = mainHandler.post {
            val fullText = streamBuffer.toString().trim()
            streamBuffer.clear()
            broadcastIntent(ACTION_RESPONSE_DONE, EXTRA_TEXT to fullText)
            broadcastStatus("Speaking…")
            synthesizeAndPlay(fullText)
        }

        override fun onError(message: String) =
            mainHandler.post { broadcastStatus("Error: $message") }
    }
}
