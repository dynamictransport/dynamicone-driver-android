package com.dynamictransport.dynamicone.core.remote

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.dynamictransport.dynamicone.core.common.AppLogger

/**
 * The office's voice through the phone's media output (docs/29 §21.2): a connected headset, wired or Bluetooth,
 * otherwise the loudspeaker. Sound is never recorded here: the phone's microphone is not used.
 */
class AudioTrackVoiceSink(private val logger: AppLogger) : VoiceSink {

    private var track: AudioTrack? = null

    @Synchronized
    override fun start() {
        if (track != null) return
        track = try {
            val format = AudioFormat.Builder()
                .setSampleRate(VoiceSink.SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val minimum = AudioTrack.getMinBufferSize(VoiceSink.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            AudioTrack(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
                format,
                maxOf(minimum, BUFFER_BYTES),
                AudioTrack.MODE_STREAM,
                AudioManager.AUDIO_SESSION_ID_GENERATE,
            ).also { it.play() }
        } catch (e: RuntimeException) {
            logger.warn("remote session voice", e)
            null
        }
    }

    @Synchronized
    override fun write(pcm: ByteArray) {
        val current = track ?: return
        try {
            // What does not fit is dropped: a voice that queues up would arrive seconds late.
            current.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
        } catch (e: RuntimeException) {
            logger.warn("remote session voice", e)
        }
    }

    @Synchronized
    override fun stop() {
        val current = track ?: return
        track = null
        try {
            current.pause()
            current.flush()
        } catch (_: RuntimeException) {
            // Already released by the system.
        }
        current.release()
    }

    private companion object {
        /** Three quarters of a second of sound: room for a network hiccup, short enough to stay a conversation. */
        const val BUFFER_BYTES = VoiceSink.SAMPLE_RATE * 2 * 3 / 4
    }
}
