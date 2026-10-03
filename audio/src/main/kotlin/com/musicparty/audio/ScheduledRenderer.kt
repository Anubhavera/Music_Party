package com.musicparty.audio

import android.media.AudioAttributes
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import com.musicparty.sync.NANOS_PER_SECOND
import com.musicparty.sync.SharedClock
import com.musicparty.transport.AudioFormat
import com.musicparty.transport.PcmEncoding
import java.util.concurrent.locks.LockSupport

interface PlaybackRenderer {
    fun start()
    fun stop()
}

/**
 * Renders buffered chunks at their scheduled instant on a dedicated high-priority
 * audio thread (architecture threading rules). The schedule is honored by aligning
 * the AudioTrack START precisely to the first chunk's local play-at; thereafter the
 * DAC keeps time and a getTimestamp()-driven drift loop trims slow divergence via
 * tiny playback-rate adjustments (never seeks — sync invariant 5).
 *
 * The same renderer serves the host (SharedClock identity ⇒ play-at on its own
 * clock) and clients (SharedClock applies the measured offset).
 *
 * Real audio sync cannot be unit-tested — verify on devices via the [onTiming]
 * logs and the click-track method (see implementation-plan.md §Verification).
 */
class ScheduledRenderer(
    private val format: AudioFormat,
    private val sharedClock: SharedClock,
    private val jitter: JitterBuffer,
    private val onTiming: (RenderTiming) -> Unit = {},
) : PlaybackRenderer {
    private val nanosPerFrame: Double = NANOS_PER_SECOND.toDouble() / format.sampleRate
    private val drift = DriftCorrector()

    @Volatile private var running = false
    private var thread: Thread? = null

    override fun start() {
        if (running) return
        running = true
        thread = Thread(::renderLoop, "mp-render").also { it.start() }
    }

    override fun stop() {
        running = false
        thread?.let { LockSupport.unpark(it); it.join(500) }
        thread = null
    }

    private fun renderLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val track = buildTrack()
        // One chunk of silence to conceal underruns without stalling the DAC.
        val silence = ByteArray(format.bytesForDurationMs(AudioConstants.CHUNK_DURATION_MS))

        try {
            if (!alignAndStart(track)) return
            var framesWritten = 0L
            var ticksSinceCorrection = 0
            while (running) {
                val now = sharedClock.localNowNanos()
                val chunk = jitter.pollDue(now, AudioConstants.RENDER_LEAD_NANOS, sharedClock::toLocalNanos)
                if (chunk == null) {
                    // Head not yet due/arrived: conceal with silence so the DAC timeline holds.
                    // NON_BLOCKING so a transiently-full buffer never stalls the audio thread.
                    track.write(silence, 0, silence.size, AudioTrack.WRITE_NON_BLOCKING)
                    framesWritten += silence.size / format.frameBytes
                    continue
                }
                track.write(chunk.payload, 0, chunk.payload.size, AudioTrack.WRITE_BLOCKING)
                framesWritten += chunk.payload.size / format.frameBytes

                if (++ticksSinceCorrection >= CORRECTION_EVERY_N_CHUNKS) {
                    ticksSinceCorrection = 0
                    correctDrift(track, chunk.seq)
                }
            }
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    /**
     * Start the track so the FIRST frame is *presented* (heard) at its local play-at.
     *
     * AudioTrack.play() does not present instantly — there is a device output-latency
     * pipeline (tens to hundreds of ms). We therefore wait until
     * (localPlayAt - outputLatency) before calling play()+write, so the audible onset
     * lands on schedule. Without this every device renders ~its own output latency late,
     * and the drift loop (which only trims *rate*) cannot remove that constant offset —
     * the result would be inter-device drift proportional to hardware latency differences.
     */
    private fun alignAndStart(track: AudioTrack): Boolean {
        while (running) {
            val head = jitter.peek()
            if (head == null) {
                LockSupport.parkNanos(1_000_000L) // 1 ms; waiting for the first chunk to arrive
                continue
            }
            startLocalNanos = sharedClock.toLocalNanos(head.playAtNanos)
            val outputLatencyNanos = outputLatencyNanos(track)

            // Park precisely until just before the (latency-compensated) onset.
            while (running) {
                val waitNanos = (startLocalNanos - outputLatencyNanos) - sharedClock.localNowNanos()
                if (waitNanos <= 0) break
                LockSupport.parkNanos(minOf(waitNanos, 2_000_000L))
            }
            if (!running) return false

            val chunk = jitter.removeFirst() ?: continue // head we aligned to
            track.play()
            track.write(chunk.payload, 0, chunk.payload.size, AudioTrack.WRITE_BLOCKING)
            return true
        }
        return false
    }

    private fun outputLatencyNanos(track: AudioTrack): Long =
        track.bufferSizeInFrames.toLong() * NANOS_PER_SECOND / format.sampleRate

    // Local-clock instant frame 0 was scheduled to be heard; basis for timing error.
    @Volatile private var startLocalNanos: Long = 0L

    private fun correctDrift(track: AudioTrack, seq: Long) {
        val ts = AudioTimestamp()
        if (!track.getTimestamp(ts)) return // timestamp not yet available
        val scheduledForFrame = startLocalNanos + (ts.framePosition * nanosPerFrame).toLong()
        val errorNanos = ts.nanoTime - scheduledForFrame
        track.playbackParams = track.playbackParams.apply { speed = drift.rateFor(errorNanos) }
        onTiming(RenderTiming(seq = seq, scheduledLocalNanos = scheduledForFrame, actualRenderNanos = ts.nanoTime))
    }

    private fun buildTrack(): AudioTrack {
        val channelMask = if (format.channelCount == 1) {
            AndroidAudioFormat.CHANNEL_OUT_MONO
        } else {
            AndroidAudioFormat.CHANNEL_OUT_STEREO
        }
        val encoding = when (format.pcmEncoding) {
            PcmEncoding.PCM_16BIT -> AndroidAudioFormat.ENCODING_PCM_16BIT
            PcmEncoding.PCM_FLOAT -> AndroidAudioFormat.ENCODING_PCM_FLOAT
        }
        val androidFormat = AndroidAudioFormat.Builder()
            .setSampleRate(format.sampleRate)
            .setChannelMask(channelMask)
            .setEncoding(encoding)
            .build()
        val minBuffer = AudioTrack.getMinBufferSize(format.sampleRate, channelMask, encoding)
        // A few chunks of headroom to absorb scheduling jitter without large added latency.
        val bufferSize = maxOf(minBuffer, format.bytesForDurationMs(AudioConstants.CHUNK_DURATION_MS * 4))

        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(androidFormat)
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
    }

    private companion object {
        const val CORRECTION_EVERY_N_CHUNKS = 25 // ~0.5 s at 20 ms chunks
    }
}
