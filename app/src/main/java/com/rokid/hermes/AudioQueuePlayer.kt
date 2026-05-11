package com.rokid.hermes

import android.media.MediaPlayer
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Plays MP3 audio chunks sequentially without overlap.
 *
 * Each chunk is written to a temp file (MediaPlayer can't play raw bytes without
 * a content provider), played, then deleted.
 *
 * Call [start] once before [enqueue]. Call [stop] to halt and drain the queue.
 */
class AudioQueuePlayer(private val cacheDir: File) {

    companion object { private const val TAG = "AudioQueuePlayer" }

    private val queue   = Channel<ByteArray>(capacity = Channel.UNLIMITED)
    private val scope   = CoroutineScope(Dispatchers.IO + Job())
    private val running = AtomicBoolean(false)

    @Volatile private var currentPlayer: MediaPlayer? = null

    fun enqueue(mp3Bytes: ByteArray) { queue.trySend(mp3Bytes) }

    fun start() {
        if (running.getAndSet(true)) return
        scope.launch {
            for (bytes in queue) {
                if (!running.get()) break
                playBlocking(bytes)
            }
        }
    }

    fun stop() {
        running.set(false)
        currentPlayer?.runCatching { stop(); release() }
        currentPlayer = null
        while (true) { queue.tryReceive().getOrNull() ?: break }
    }

    fun clear() {
        while (true) { queue.tryReceive().getOrNull() ?: break }
    }

    // -----------------------------------------------------------------------

    private fun playBlocking(mp3Bytes: ByteArray) {
        val tmp = File(cacheDir, "tts_${UUID.randomUUID()}.mp3")
        try {
            FileOutputStream(tmp).use { it.write(mp3Bytes) }
            val latch  = java.util.concurrent.CountDownLatch(1)
            val player = MediaPlayer()
            currentPlayer = player
            player.setDataSource(tmp.absolutePath)
            player.setOnCompletionListener { it.release(); currentPlayer = null; latch.countDown() }
            player.setOnErrorListener { mp, what, extra ->
                Log.e(TAG, "MediaPlayer error what=$what extra=$extra")
                mp.release(); currentPlayer = null; latch.countDown(); true
            }
            player.prepare()
            player.start()
            latch.await()
        } catch (e: Exception) {
            Log.e(TAG, "playBlocking: ${e.message}")
        } finally {
            tmp.delete()
        }
    }
}
