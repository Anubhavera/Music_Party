# API Contracts — Wire Protocol, Clock Sync, Transport Interface

Referenced on demand (not auto-loaded). The authoritative spec for how host and
clients talk. Read with `.claude/rules/architecture.md` (invariants) and
`data-models.md` (structs). Treat everything from the wire as **untrusted** —
bounds-check before use.

> Status: **design spec, pre-implementation.** Field sizes are the intended
> starting point; lock exact byte layouts when `:transport` is built (M1/M3).

## Transport model

- Host ⇄ client over a local link. MVP: per-client **unicast UDP** for audio +
  a small reliable channel for control (TCP, or UDP with app-level ACK).
- All audio is unicast per client. No multicast/broadcast (see architecture rule 6).

## Message framing

Every datagram starts with a 1-byte `type`, then a type-specific body.
All multi-byte integers are **big-endian**. Timestamps are **int64 nanoseconds**
on the sender's `CLOCK_MONOTONIC` unless stated otherwise.

| `type` | Name        | Channel  | Direction        |
|-------:|-------------|----------|------------------|
| `0x01` | HELLO       | control  | client → host    |
| `0x02` | WELCOME     | control  | host → client    |
| `0x10` | SYNC_PING   | control  | client → host    |
| `0x11` | SYNC_PONG   | control  | host → client    |
| `0x20` | AUDIO_CHUNK | audio    | host → client    |
| `0x30` | TRANSPORT   | control  | host → client    |
| `0x31` | ACK         | control  | client → host    |

### HELLO / WELCOME (join handshake)
- `HELLO`: `{ protocolVersion: u16, clientName: utf8(≤32B), capabilities: u16 }`.
- `WELCOME`: `{ accepted: u8, sessionId: u32, audioFormat: AudioFormat,
  latencyBudgetNanos: i64, clientId: u32 }`. On reject, `accepted = 0` + reason byte.
- Clients must adopt the host's `audioFormat` and `latencyBudgetNanos` verbatim.

### Clock sync — NTP-style 4-timestamp exchange
The core of synchronization. Client drives it periodically.

1. Client sends `SYNC_PING { t0: i64 }` (t0 = client send time).
2. Host stamps receive `t1` and reply send `t2`, returns
   `SYNC_PONG { t0, t1, t2 }`.
3. Client records `t3` on receipt and computes:

```
offset = ((t1 - t0) + (t2 - t3)) / 2     // client - host
delay  = (t3 - t0) - (t2 - t1)           // round trip minus host processing
```

Filtering rules (must implement):
- Take a burst of N pings (e.g., 8). Keep the samples with the **lowest `delay`**
  (least jitter), median-filter their `offset`. Low delay ⇒ trustworthy offset.
- Maintain `offsetNanos` as the current best estimate. Convert host time to local:
  `localTimeNanos = hostTimeNanos + offsetNanos` *(offset = client − host)*.
  **Pick one sign convention and keep it identical everywhere** — mismatched sign
  is the classic sync bug. (Convention here: `offset = clientClock − hostClock`.)
- Re-sync every ~2–5s; back off once stable, tighten if `delay` variance rises.

### AUDIO_CHUNK
`{ seq: u32, playAtNanos: i64 (host clock), flags: u8, payloadLen: u16, payload }`.
- `playAtNanos = hostNow + LATENCY_BUDGET` set by the host when emitting.
- Client converts to local time via `offsetNanos`, buffers by `seq`, renders at
  the local instant. Late chunks (past their play-at) are **dropped**, not rushed.
- MVP `payload` = raw PCM (see AudioFormat). M6: `flags` bit marks Opus frames.

### TRANSPORT (playback control) / ACK
- `TRANSPORT { command: u8, atNanos: i64, arg: i64 }` where `command ∈
  {PLAY, PAUSE, SEEK, STOP}`. `atNanos` = host-clock instant the command takes
  effect (schedule control changes too, so all devices act together). `arg`
  carries the seek position for SEEK.
- Control messages are delivered reliably; client returns `ACK { command, seq }`.

## Transport interface contract (`:transport`)

Concrete transports implement one interface; nothing above `:transport` knows which.

```kotlin
interface Transport {
    val incoming: Flow<InboundMessage>           // decoded, validated messages
    suspend fun start(role: Role)                 // Host or Client
    suspend fun send(to: ClientId, msg: OutboundMessage)   // host → one client
    suspend fun broadcastUnicast(msg: OutboundMessage)     // host → each client, unicast
    fun connectedClients(): StateFlow<List<ClientInfo>>
    suspend fun stop()
}
```

Contract requirements:
- `broadcastUnicast` sends an individual unicast copy per client — **never** a
  network broadcast.
- Implementations own discovery/setup details (UDP sockets + `NsdManager`;
  `startLocalOnlyHotspot` for offline; later Nearby Connections `P2P_STAR`) and
  must **discover the host gateway IP at runtime** — never hardcode `192.168.x.1`.
- `incoming` emits only **validated** messages; malformed packets are dropped at
  this layer and never propagate upward.

## Discovery

- **Offline / local:** host registers an `NsdManager` (mDNS) service
  `_musicparty._udp`; clients browse and resolve the host IP+port. Works on the
  host's `startLocalOnlyHotspot` subnet.
- **Online (post-MVP):** short room code via a cloud signaling endpoint; falls
  back to NSD on the same LAN.
