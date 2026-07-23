package dev.tyler.ringtonestudio.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack

// Static-mode AudioTrack playback of rendered PCM. AudioTrack needs no Context (see Sudoku's
// SolveFeedback.kt for the precedent this follows) so this is plain android.media, sandbox-safe.
// Fail-soft throughout: a broken preview must never crash the Composer.
//
// Not thread-safe by itself — `track` has no synchronization. Callers must confine every call
// (play/stop) to one thread (the caller does this by only ever calling play() after hopping
// back to Main from the render coroutine). AudioTrack's own position-listener callbacks then
// land on that same thread too, since Android binds them to the constructing thread's Looper.
class Preview {
    private var track: AudioTrack? = null

    /** Stops any current playback and plays [pcm]. [onFinished] fires once, from playback
     *  completion or a construction failure — NOT from an explicit [stop] (the caller already
     *  knows it stopped things itself, so [stop] doesn't loop back through this callback). */
    fun play(pcm: ShortArray, sampleRate: Int, onFinished: () -> Unit) {
        stop()
        try {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val format = AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val newTrack = AudioTrack(
                attributes,
                format,
                pcm.size * 2,
                AudioTrack.MODE_STATIC,
                AudioManager.AUDIO_SESSION_ID_GENERATE,
            )
            newTrack.write(pcm, 0, pcm.size)
            newTrack.setNotificationMarkerPosition(pcm.size)
            newTrack.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(t: AudioTrack?) {
                    stop()
                    onFinished()
                }
                override fun onPeriodicNotification(t: AudioTrack?) = Unit
            })
            track = newTrack
            newTrack.play()
        } catch (e: Exception) {
            track = null
            onFinished()
        }
    }

    /** Idempotent — safe to call whether or not playback is active. */
    fun stop() {
        val current = track ?: return
        track = null
        // stop() and release() attempted independently: if stop() throws (e.g. already
        // stopped after reaching its natural end), release() must still run or the
        // AudioTrack's native resources leak.
        try {
            current.stop()
        } catch (e: Exception) {
        }
        try {
            current.release()
        } catch (e: Exception) {
        }
    }
}
