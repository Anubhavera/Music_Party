package com.musicparty.transport

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.net.InetSocketAddress

/**
 * mDNS/NSD discovery on the local subnet (works on the host's startLocalOnlyHotspot
 * network). The host registers `_musicparty._udp`; clients browse, resolve, and learn
 * the host IP+port at runtime — never hardcode 192.168.x.1 (architecture / api-contracts).
 */
class NsdDiscovery(context: Context) {

    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager

    /** Handle returned to the host so it can withdraw its advertisement on stop. */
    class Registration internal constructor(
        private val nsd: NsdManager,
        private val listener: NsdManager.RegistrationListener,
    ) {
        fun unregister() = runCatching { nsd.unregisterService(listener) }
    }

    fun registerHost(port: Int, serviceName: String = "MusicParty"): Registration {
        val info = NsdServiceInfo().apply {
            this.serviceName = serviceName
            this.serviceType = NSD_SERVICE_TYPE
            this.port = port
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        return Registration(nsd, listener)
    }

    /**
     * Emits resolved host endpoints as they are discovered. Cold flow: discovery
     * starts on collection and stops (awaitClose) when the collector cancels.
     */
    fun discoverHosts(): Flow<InetSocketAddress> = callbackFlow {
        // A fresh resolve listener per resolution: resolveService is not safely reentrant.
        fun resolveListener() = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceResolved(info: NsdServiceInfo) {
                @Suppress("DEPRECATION") val host = info.host ?: return
                trySend(InetSocketAddress(host, info.port))
            }
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                close(IllegalStateException("NSD discovery start failed: $errorCode"))
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceType.trimEnd('.') != NSD_SERVICE_TYPE.trimEnd('.')) return
                nsd.resolveService(service, resolveListener())
            }

            override fun onServiceLost(service: NsdServiceInfo) {}
        }

        nsd.discoverServices(NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        awaitClose { runCatching { nsd.stopServiceDiscovery(discoveryListener) } }
    }
}
