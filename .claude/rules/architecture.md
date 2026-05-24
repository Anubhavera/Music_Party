# Architecture Rules & Invariants

System-design rules for Music Party. These are **must-follow** — violating them
breaks synchronization, which is the entire point of the app. Read alongside
`.claude/docs/api-contracts.md` (protocol) and `data-models.md`.

## Roles

- Exactly **one host** per session. The host owns the music source and the master clock.
- **N clients** connect to the host. Clients are pure renderers — they never decide *when* to play, only translate the host's schedule into their own clock.
- A session is host-centric (star topology). Clients do not talk to each other.

## Sync invariants (never violate)

1. **Single master clock.** The host's `CLOCK_MONOTONIC` (via
   `System.nanoTime()`) is the *only* time authority. Wall-clock time
   (`currentTimeMillis`) must **never** be used for scheduling — it is not
   monotonic and can jump.
2. **Clients estimate offset, never average clocks.** Each client computes its
   own `offset` to the host using the NTP-style 4-timestamp exchange (see
   api-contracts.md). It converts every host timestamp into local time as
   `localTime = hostTime - offset`. No global averaging, no client-to-client sync.
3. **Common latency budget.** Every chunk carries an absolute **play-at** time =
   `hostNow + LATENCY_BUDGET`. The host applies the *same* budget to its own
   output. Default budget ~300ms; tunable 150–400ms. The budget must exceed the
   worst-case (network jitter + decode + device output latency) of any device.
4. **Schedule, don't chase.** Render each chunk *at* its play-at instant. Never
   "play as soon as it arrives" and never speed up to catch up — that defeats sync.
5. **Drift correction is sample-level only.** To counter DAC drift (tens of ppm),
   adjust via adaptive resampling or single-sample insert/drop to hold a target
   buffer depth. Never do large jumps/seeks to correct drift mid-playback.
6. **Unicast only for audio.** Send a copy to each client over unicast UDP. Never
   WiFi multicast/broadcast for audio payload (lowest-rate, unACKed → dropouts).

## Module boundaries

```
:app  ──uses──▶  :audio  ──uses──▶  :transport
   └────────────uses──────────────▶  :sync  ◀──used by── :audio, :transport
```

- **`:sync`** — pure Kotlin, **zero Android/IO dependencies**. Offset math must be
  unit-testable with synthetic timestamps. No sockets, no `Context`.
- **`:transport`** — owns all networking (UDP sockets, `startLocalOnlyHotspot`,
  `NsdManager`). Exposes the `Transport` interface only. Swappable implementations
  (`WifiUnicastTransport`, later `NearbyConnectionsTransport`). **Nothing above
  this layer may import a concrete transport.**
- **`:audio`** — host decode→PCM→chunk and client jitter-buffer→scheduled render.
  Depends on `:sync` for time and `:transport` for IO via interfaces.
- **`:app`** — UI + session orchestration only. No raw socket or PCM handling.

## Threading rules

- Audio rendering runs on a dedicated high-priority thread
  (`THREAD_PRIORITY_AUDIO`). Never block it on network or allocation.
- Network receive runs off the audio thread; hand chunks to the jitter buffer via
  a lock-free / bounded queue. Drop late chunks rather than stall.
- UI never touches the audio or socket threads directly — communicate via
  state holders (e.g., `StateFlow`).

## Failure & scope rules

- A client falling behind degrades **only that client** (it drops/mutes), never
  the host or other clients.
- Keep `WifiUnicastTransport` as the universal fallback — Nearby Connections
  requires Google Play Services and must never become a hard dependency.
- Do not add cloud/account/queue features before M3 (two-phone sync) is proven.
  The sync engine is the risk; everything else is secondary.
