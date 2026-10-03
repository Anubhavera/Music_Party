package com.musicparty.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.musicparty.transport.AudioFormat
import com.musicparty.transport.PcmEncoding
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Decodes a local audio file (content:// or file://) to raw PCM via the platform
 * MediaExtractor + MediaCodec. No playback clock is involved — PCM is handed to a
 * suspend callback so the host engine can pace emission and own the schedule.
 *
 * The session [AudioFormat] is whatever the decoder outputs (file-native rate/
 * channels), reported via [onFormat]; clients adopt it verbatim. MVP assumes
 * 16-bit PCM output, which is the MediaCodec default for audio decoders.
 */
class PcmDecoder(private val context: Context) {

    /**
     * Decode the whole track from the beginning.
     * @param onFormat called once when the output PCM format is known.
     * @param onPcm called with each decoded PCM buffer; suspends to apply backpressure/pacing.
     * @return true if decoding completed end-of-stream, false if cancelled.
     */
    suspend fun decode(
        uri: Uri,
        onFormat: suspend (AudioFormat) -> Unit,
        onPcm: suspend (ByteArray, Int) -> Unit,
    ): Boolean = decodeFrom(uri, startMs = 0L, onFormat = onFormat, onPcm = onPcm)

    /** Decode starting at [startMs] (seeks to the nearest sync sample at/before it). */
    suspend fun decodeFrom(
        uri: Uri,
        startMs: Long,
        onFormat: suspend (AudioFormat) -> Unit,
        onPcm: suspend (ByteArray, Int) -> Unit,
    ): Boolean {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = selectAudioTrack(extractor) ?: return false
            extractor.selectTrack(trackIndex)
            if (startMs > 0L) extractor.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val inputFormat = extractor.getTrackFormat(trackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: return false

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(inputFormat, null, null, 0)
                start()
            }

            var formatReported = false
            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false

            while (!sawOutputEos) {
                coroutineContext.ensureActive()

                if (!sawInputEos) {
                    val inIndex = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val inBuf = codec.getInputBuffer(inIndex)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                when (val outIndex = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!formatReported) {
                            onFormat(codec.outputFormat.toAudioFormat())
                            formatReported = true
                        }
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> { /* nothing ready yet */ }
                    else -> if (outIndex >= 0) {
                        if (!formatReported) {
                            onFormat(codec.outputFormat.toAudioFormat())
                            formatReported = true
                        }
                        if (info.size > 0) {
                            val outBuf = codec.getOutputBuffer(outIndex)!!
                            val pcm = ByteArray(info.size)
                            outBuf.position(info.offset)
                            outBuf.get(pcm, 0, info.size)
                            onPcm(pcm, info.size)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) sawOutputEos = true
                    }
                }
            }
            return true
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun selectAudioTrack(extractor: MediaExtractor): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
            if (mime?.startsWith("audio/") == true) return i
        }
        return null
    }

    private fun MediaFormat.toAudioFormat(): AudioFormat {
        val sampleRate = getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        return AudioFormat(sampleRate, channels, PcmEncoding.PCM_16BIT)
    }

    private companion object {
        const val TIMEOUT_US = 10_000L
    }
}
