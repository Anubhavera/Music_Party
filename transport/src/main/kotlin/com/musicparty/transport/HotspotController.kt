package com.musicparty.transport

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Offline-mode hotspot state surfaced to the UI (so it can render a QR/credentials). */
sealed interface HotspotState {
    data object Starting : HotspotState
    data class Active(val ssid: String?, val passphrase: String?) : HotspotState
    data class Failed(val reason: Int) : HotspotState
    data object Stopped : HotspotState
}

/**
 * Brings up a local-only WiFi hotspot (no internet) so clients can join offline
 * (M5). The SSID/passphrase are system-generated; we surface them for a join QR.
 * The reservation is released when the collector cancels.
 *
 * Note (open risk, implementation-plan.md): startLocalOnlyHotspot may drop the
 * host's own WiFi while active — acceptable for the local-file MVP.
 */
class HotspotController(context: Context) {

    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    fun start(): Flow<HotspotState> = callbackFlow {
        trySend(HotspotState.Starting)
        val callback = object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) {
                trySend(reservation.toState())
                // Closed in awaitClose via the captured reference below.
                reservationRef = reservation
            }

            override fun onStopped() {
                trySend(HotspotState.Stopped)
            }

            override fun onFailed(reason: Int) {
                trySend(HotspotState.Failed(reason))
            }
        }

        wifi.startLocalOnlyHotspot(callback, null)
        awaitClose { runCatching { reservationRef?.close() } }
    }

    // Held so awaitClose can release the reservation. Single hotspot per controller.
    @Volatile
    private var reservationRef: WifiManager.LocalOnlyHotspotReservation? = null

    private fun WifiManager.LocalOnlyHotspotReservation.toState(): HotspotState.Active =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val config = softApConfiguration
            HotspotState.Active(
                ssid = config.ssid,
                passphrase = config.passphrase,
            )
        } else {
            @Suppress("DEPRECATION")
            val config = wifiConfiguration
            HotspotState.Active(ssid = config?.SSID, passphrase = config?.preSharedKey)
        }
}
