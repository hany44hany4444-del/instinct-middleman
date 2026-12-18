package com.instinct.middleman.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Base64
import android.util.Log
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Plays a voice clip that the paired client sends in pieces.
 *
 * The clip arrives as `say.audio` commands: one per chunk, each carrying the same
 * id, its index and the total. The bytes go to a private temp file and nothing is
 * decoded until the last chunk lands; then the file plays once, over the speaker,
 * ducking whatever else was playing, and is deleted. Nothing is kept afterwards.
 */
object AudioPlayer {

    private const val TAG = "AudioPlayer"

    /** A clip is at most this big. Anything longer is refused, not buffered. */
    const val MAX_BYTES = 8 * 1024 * 1024

    /** Chunks that belong to the same clip, keyed by the sender's id. */
    private val pending = HashMap<String, Job>()

    private class Job(val total: Int, val file: File) {
        var next = 0
        var bytes = 0L
    }

    /**
     * One chunk. Returns null until the clip is complete, then the result of
     * playing it, so the caller can answer `ok` only once it has been heard.
     */
    fun receive(context: Context, id: String, index: Int, total: Int, data: String): Result? {
        val ready = synchronized(this) { accept(context, id, index, total, data) } ?: return null
        return play(context, ready)
    }

    /** Adds one chunk; returns the finished file on the last one. */
    private fun accept(context: Context, id: String, index: Int, total: Int, data: String): File? {
        if (id.isEmpty()) throw IllegalArgumentException("missing argument 'id'")
        if (total <= 0 || total > 512) throw IllegalArgumentException("bad 'total'")
        if (index < 0 || index >= total) throw IllegalArgumentException("bad 'index'")

        val job = pending[id] ?: run {
            val dir = File(context.cacheDir, "say").apply { mkdirs() }
            Job(total, File(dir, "clip-$id.part")).also { pending[id] = it }
        }
        if (job.total != total) {
            cleanup(id)
            throw IllegalArgumentException("'total' changed mid clip")
        }
        if (index != job.next) {
            cleanup(id)
            throw IllegalStateException("expected chunk ${job.next}, got $index")
        }

        val bytes = Base64.decode(data, Base64.NO_WRAP)
        job.bytes += bytes.size
        if (job.bytes > MAX_BYTES) {
            cleanup(id)
            throw IllegalArgumentException("clip is bigger than ${MAX_BYTES / (1024 * 1024)} MB")
        }
        job.file.appendBytes(bytes)
        job.next += 1

        if (job.next < job.total) return null

        pending.remove(id)
        return job.file
    }

    class Result(val ms: Long, val bytes: Long)

    /** Plays one file to the end, then deletes it. */
    private fun play(context: Context, file: File): Result {
        val size = file.length()
        if (size == 0L) {
            file.delete()
            throw IllegalStateException("empty clip")
        }
        val audio = context.getSystemService(AudioManager::class.java)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .build()
        audio?.requestAudioFocus(focus)

        val player = MediaPlayer()
        val done = CountDownLatch(1)
        val started = System.currentTimeMillis()
        try {
            player.setAudioAttributes(attrs)
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { done.countDown() }
            player.setOnErrorListener { _, what, extra ->
                Log.w(TAG, "playback error $what/$extra")
                done.countDown()
                true
            }
            player.prepare()
            player.start()
            done.await(120, TimeUnit.SECONDS)
            return Result(System.currentTimeMillis() - started, size)
        } finally {
            runCatching { player.stop() }
            runCatching { player.release() }
            file.delete()
            audio?.abandonAudioFocusRequest(focus)
        }
    }

    /** Drops a clip that was never finished, and any leftovers from a crash. */
    @Synchronized
    fun cleanup(id: String) {
        pending.remove(id)?.file?.delete()
    }

    fun sweep(context: Context) {
        runCatching {
            File(context.cacheDir, "say").listFiles()?.forEach { it.delete() }
        }
    }
}
