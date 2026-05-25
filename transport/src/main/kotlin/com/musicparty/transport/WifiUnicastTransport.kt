package com.musicparty.transport

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Per-client unicast UDP transport over the local WiFi/hotspot subnet (MVP).
 *
 * Audio and control share one UDP socket. The host learns each client's address
 * from its first datagram and assigns a [ClientId]; clients learn the host address
 * from NSD. broadcastUnicast sends one individual datagram per client — never a
 * network broadcast (architecture rule 6). Malformed datagrams are dropped here.
 *
 * Reliability for control messages (retransmit-until-ACK) is an orchestration concern
 * layered on top of [send]; this class provides best-effort datagram delivery.
 */
class WifiUnicastTransport(
    context: Context,
    parentScope: CoroutineScope,
    private val port: Int = DEFAULT_AUDIO_PORT,
) : Transport {

    private val appContext = context.applicationContext
    private val scope = parentScope + SupervisorJob(parentScope.coroutineContext[Job])
    private val nsd = NsdDiscovery(appContext)

    private val _incoming = MutableSharedFlow<InboundMessage>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST, // never block the receive loop
    )
    override val incoming: Flow<InboundMessage> = _incoming.asSharedFlow()

    private val _clients = MutableStateFlow<List<ClientInfo>>(emptyList())
    override fun connectedClients(): StateFlow<List<ClientInfo>> = _clients.asStateFlow()

    private lateinit var role: Role
    private var socket: DatagramSocket? = null
    private var receiveJob: Job? = null
    private var registration: NsdDiscovery.Registration? = null
    private var discoveryJob: Job? = null

    // Host: client address registry. Client: only the host address matters.
    private val addressToId = ConcurrentHashMap<InetSocketAddress, ClientId>()
    private val idToAddress = ConcurrentHashMap<ClientId, InetSocketAddress>()
    private val nextClientId = AtomicLong(1L) // 0 is reserved for the host
    @Volatile private var hostAddress: InetSocketAddress? = null

    override suspend fun start(role: Role) {
        this.role = role
        // Create unbound, set SO_REUSEADDR, THEN bind — setting it after bind is a no-op,
        // and reuse matters for a quick stop()/start() cycle on the same host port.
        val bindPort = if (role == Role.HOST) port else 0
        socket = DatagramSocket(null).apply {
            reuseAddress = true
            bind(java.net.InetSocketAddress(bindPort))
        }
        receiveJob = scope.launch(Dispatchers.IO) { receiveLoop() }
        when (role) {
            Role.HOST -> registration = nsd.registerHost(port)
            Role.CLIENT -> startHostDiscovery()
        }
    }

    private fun startHostDiscovery() {
        discoveryJob = scope.launch {
            nsd.discoverHosts().collect { resolved ->
                if (hostAddress == null) {
                    hostAddress = resolved
                    idToAddress[ClientId.HOST] = resolved
                    _clients.update { listOf(ClientInfo(ClientId.HOST, "Host")) }
                }
            }
        }
    }

    private suspend fun receiveLoop() {
        val sock = socket ?: return
        val buffer = ByteArray(MAX_AUDIO_PAYLOAD_BYTES + 64)
        val packet = DatagramPacket(buffer, buffer.size)
        while (scope.isActive) {
            try {
                sock.receive(packet)
            } catch (_: SocketException) {
                return // socket closed during stop()
            }
            val message = MessageCodec.decode(packet.data, packet.length) ?: continue
            val sender = InetSocketAddress(packet.address, packet.port)
            val from = identify(sender)
            _incoming.tryEmit(InboundMessage(from, message))
        }
    }

    /** Map a datagram source to a ClientId, registering new clients on the host. */
    private fun identify(sender: InetSocketAddress): ClientId {
        if (role == Role.CLIENT) return ClientId.HOST
        addressToId[sender]?.let { return it }
        val id = ClientId(nextClientId.getAndIncrement())
        addressToId[sender] = id
        idToAddress[id] = sender
        _clients.update { current ->
            if (current.any { it.clientId == id }) current
            else current + ClientInfo(id, name = "Client ${id.value}")
        }
        return id
    }

    override suspend fun send(to: ClientId, msg: OutboundMessage) {
        val target = if (role == Role.CLIENT) hostAddress else idToAddress[to]
        target ?: return // not yet discovered / unknown client — drop
        sendTo(target, msg)
    }

    override suspend fun broadcastUnicast(msg: OutboundMessage) {
        val bytes = MessageCodec.encode(msg)
        val targets = idToAddress.filterKeys { it != ClientId.HOST }.values.toList()
        withContext(Dispatchers.IO) {
            for (addr in targets) sendDatagram(addr, bytes)
        }
    }

    private suspend fun sendTo(target: InetSocketAddress, msg: OutboundMessage) {
        val bytes = MessageCodec.encode(msg)
        withContext(Dispatchers.IO) { sendDatagram(target, bytes) }
    }

    private fun sendDatagram(target: InetSocketAddress, bytes: ByteArray) {
        val sock = socket ?: return
        runCatching { sock.send(DatagramPacket(bytes, bytes.size, target)) }
    }

    /** Host helper: update a client's clock/buffer metrics for the UI. */
    fun updateClientMetrics(id: ClientId, offsetNanos: Long, lastSeenNanos: Long, bufferHealth: Float) {
        _clients.update { list ->
            list.map { if (it.clientId == id) it.copy(offsetNanos = offsetNanos, lastSeenNanos = lastSeenNanos, bufferHealth = bufferHealth) else it }
        }
    }

    override suspend fun stop() {
        registration?.unregister()
        registration = null
        discoveryJob?.cancel()
        discoveryJob = null
        receiveJob?.cancelAndJoin()
        receiveJob = null
        socket?.close()
        socket = null
        addressToId.clear()
        idToAddress.clear()
        _clients.update { emptyList() }
        hostAddress = null
    }
}
