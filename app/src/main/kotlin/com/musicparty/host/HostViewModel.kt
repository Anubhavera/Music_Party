package com.musicparty.host

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musicparty.audio.HostStreamEngine
import com.musicparty.audio.PlaybackState
import com.musicparty.audio.TrackRef
import com.musicparty.transport.HotspotController
import com.musicparty.transport.HotspotState
import com.musicparty.transport.TransportFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HostViewModel(app: Application) : AndroidViewModel(app) {

    // Engine outlives a single recomposition but is owned by the VM; its own scope
    // so socket teardown can run on clear without being pre-cancelled.
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val transport = TransportFactory.createWifiUnicast(app, engineScope)
    private val engine = HostStreamEngine(app, engineScope, transport)
    private val hotspot = HotspotController(app)

    val playback: StateFlow<PlaybackState> = engine.playback
    val positionMs: StateFlow<Long> = engine.positionMs
    val clients = engine.clients
    val format = engine.format

    private val _track = MutableStateFlow<TrackRef?>(null)
    val track: StateFlow<TrackRef?> = _track.asStateFlow()

    private val _hotspot = MutableStateFlow<HotspotState?>(null)
    val hotspotState: StateFlow<HotspotState?> = _hotspot.asStateFlow()

    init {
        viewModelScope.launch { engine.start() }
    }

    fun pickTrack(uri: Uri) {
        val track = readTrack(uri)
        _track.value = track
        engine.play(track)
    }

    fun play() = engine.resume()
    fun pause() = engine.pause()
    fun stop() = engine.stop()
    fun seekTo(positionMs: Long) = engine.seekTo(positionMs)

    fun startHotspot() {
        engineScope.launch { hotspot.start().collect { _hotspot.value = it } }
    }

    private fun readTrack(uri: Uri): TrackRef {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(getApplication(), uri)
            TrackRef(
                uri = uri.toString(),
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?: uri.lastPathSegment ?: "Unknown track",
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L,
            )
        } catch (_: Exception) {
            TrackRef(uri.toString(), uri.lastPathSegment ?: "Unknown track")
        } finally {
            runCatching { retriever.release() }
        }
    }

    override fun onCleared() {
        engineScope.launch {
            withContext(NonCancellable) { engine.shutdown() }
            engineScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }
}
