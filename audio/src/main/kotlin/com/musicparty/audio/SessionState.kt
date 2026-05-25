package com.musicparty.audio

/** Coarse playback state surfaced to the UI (data-models.md). */
enum class PlaybackState { IDLE, BUFFERING, PLAYING, PAUSED, STOPPED }

/** A local track chosen on the host. uri is a content:// or file:// string. */
data class TrackRef(
    val uri: String,
    val title: String,
    val artist: String? = null,
    val durationMs: Long = 0L,
)

/** Connection lifecycle on a client. */
enum class ClientConnectionState { DISCOVERING, JOINING, CONNECTED, DISCONNECTED }
