# Data Models

Referenced on demand. The core data structures and audio parameters for Music
Party. These are **design sketches** to lock shared vocabulary — exact field
types get finalized as each module is built. Signatures shown in Kotlin for
clarity; they are documentation, not committed code yet.

## Audio format (host-authoritative)

The host picks the format and clients adopt it verbatim (sent in `WELCOME`).

```kotlin
data class AudioFormat(
    val sampleRate: Int = 48_000,        // Hz; 48k is the Android/Opus native rate
    val channelCount: Int = 2,           // stereo
    val pcmEncoding: PcmEncoding = PcmEncoding.PCM_16BIT,
)
```

- **Chunk size:** target ~10–20 ms of audio per `AUDIO_CHUNK` (small enough for
  low scheduling granularity, large enough to amortize packet overhead). At
  48 kHz/stereo/16-bit, 20 ms ≈ 3840 bytes PCM — comfortably one UDP datagram.
- **Bitrate (raw PCM):** ~1.4 Mbps; trivial on local WiFi. Opus (M6) drops this
  by ~10× and adds loss resilience.

## Time & sync

```kotlin
@JvmInline value class HostTimeNanos(val value: Long)    // host CLOCK_MONOTONIC
@JvmInline value class LocalTimeNanos(val value: Long)   // this device's CLOCK_MONOTONIC

data class ClockSample(
    val t0: Long, val t1: Long, val t2: Long, val t3: Long,
) {
    val offsetNanos: Long get() = ((t1 - t0) + (t2 - t3)) / 2   // client - host
    val delayNanos:  Long get() = (t3 - t0) - (t2 - t1)
}

data class ClockEstimate(
    val offsetNanos: Long,        // best filtered estimate (client - host)
    val confidenceNanos: Long,    // ~ min observed delay; lower = better
    val updatedAt: LocalTimeNanos,
)

// Convention (keep identical everywhere): offset = clientClock - hostClock
//   localTimeNanos = hostTimeNanos + offsetNanos
const val LATENCY_BUDGET_NANOS: Long = 300_000_000L   // 300 ms; tune 150–400 ms
```

## Audio chunk

```kotlin
data class AudioChunk(
    val seq: Long,                 // monotonic, gap-detectable
    val playAtNanos: Long,         // absolute render instant, HOST clock
    val isOpus: Boolean = false,   // false = raw PCM (MVP)
    val payload: ByteArray,        // PCM frames or Opus packet
)
```

Client-side jitter buffer keys chunks by `seq`, orders them, and renders each at
`playAtNanos` translated to local time. A chunk whose local play-at is already in
the past is dropped (count it as a late/loss metric).

## Session & client state

```kotlin
enum class Role { HOST, CLIENT }

enum class PlaybackState { IDLE, BUFFERING, PLAYING, PAUSED }

data class ClientInfo(
    val clientId: Long,
    val name: String,
    val offsetNanos: Long,         // latest clock estimate
    val lastSeenNanos: Long,
    val bufferHealth: Float,       // 0..1, for host-side monitoring
)

data class SessionState(
    val role: Role,
    val sessionId: Long,
    val format: AudioFormat,
    val latencyBudgetNanos: Long,
    val playback: PlaybackState,
    val currentTrack: TrackRef?,
    val clients: List<ClientInfo>, // host view; empty on clients
)
```

## Playback control

```kotlin
enum class PlaybackCommand { PLAY, PAUSE, SEEK, STOP }

data class ScheduledControl(
    val command: PlaybackCommand,
    val effectiveAtNanos: Long,    // HOST clock; all devices act together
    val seekPositionMs: Long = 0,  // used for SEEK
)
```

## Music source (local files, MVP)

```kotlin
data class TrackRef(
    val uri: String,               // content:// or file:// on the host device
    val title: String,
    val artist: String?,
    val durationMs: Long,
)
```

## Verification metrics (instrumented)

```kotlin
data class RenderTiming(
    val seq: Long,
    val scheduledLocalNanos: Long, // playAt translated to local clock
    val actualRenderNanos: Long,   // from AudioTrack.getTimestamp()
) {
    val errorNanos: Long get() = actualRenderNanos - scheduledLocalNanos
}
// Inter-device drift = difference of per-seq actualRenderNanos across devices,
// compared on the host clock. Target < 20ms, aim < 5ms.
```
