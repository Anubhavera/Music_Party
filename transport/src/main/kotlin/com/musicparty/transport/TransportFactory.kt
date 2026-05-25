package com.musicparty.transport

import android.content.Context
import kotlinx.coroutines.CoroutineScope

/**
 * Construction seam. Layers above :transport depend on the [Transport] interface
 * and obtain an instance here, so they never import a concrete implementation
 * (architecture.md — swappable transports). Swap to NearbyConnectionsTransport (M7)
 * by changing only this factory.
 */
object TransportFactory {
    fun createWifiUnicast(
        context: Context,
        scope: CoroutineScope,
        port: Int = DEFAULT_AUDIO_PORT,
    ): Transport = WifiUnicastTransport(context, scope, port)
}
