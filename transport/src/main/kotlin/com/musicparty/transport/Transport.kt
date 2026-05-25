package com.musicparty.transport

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Host-side view of one connected client (data-models.md ClientInfo). */
data class ClientInfo(
    val clientId: ClientId,
    val name: String,
    val offsetNanos: Long = 0L,
    val lastSeenNanos: Long = 0L,
    val bufferHealth: Float = 1f,
)

/**
 * The one networking seam. Concrete transports (WifiUnicastTransport now,
 * NearbyConnectionsTransport later) implement this; nothing above :transport knows
 * which is in use (architecture.md). See api-contracts.md for the contract.
 *
 * Contract:
 *  - [broadcastUnicast] sends an individual unicast copy per client — NEVER a
 *    network broadcast/multicast (architecture rule 6).
 *  - [incoming] emits only validated messages; malformed datagrams are dropped here.
 *  - Implementations discover the host gateway IP at runtime — never hardcode 192.168.x.1.
 */
interface Transport {
    /** Validated inbound messages. Hot flow; collect promptly and hand audio chunks to the jitter buffer. */
    val incoming: Flow<InboundMessage>

    suspend fun start(role: Role)

    /** Host → one client. On a client, [to] is ignored (only the host is reachable). */
    suspend fun send(to: ClientId, msg: OutboundMessage)

    /** Host → every connected client, one unicast datagram each. */
    suspend fun broadcastUnicast(msg: OutboundMessage)

    fun connectedClients(): StateFlow<List<ClientInfo>>

    suspend fun stop()
}
