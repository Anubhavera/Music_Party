# Multi-Device Synchronized Music Playback — Implementation Plan

> Committed copy of the approved plan so it travels with the repo (the plan-mode
> file lives outside the repo and is ephemeral). High-level summary lives in
> `/CLAUDE.md`; invariants in `.claude/rules/`; protocol in `.claude/docs/`.

## Context

**Goal:** An Android app that lets several phones at a party act like one speaker
array — all playing the *same* music in tight sync, so it sounds like a single
source rather than an echo. Motivating scenario: someone forgot the speaker, so
people chain their phones together. The repo started greenfield.

**What "sub-zero latency" really means here:** true zero/negative latency is
impossible. The real target is **imperceptible inter-device drift** — under ~20ms
between devices (human comb-filtering/echo threshold ~5ms; Snapcast hits <1ms).
We achieve this NOT by minimizing latency, but by giving every device the **same
fixed latency budget** anchored to a shared clock. A few hundred ms behind "live"
is irrelevant for music; only *relative* alignment between phones matters.

### Architecture decision (the pivotal reframe)
We do **not** stream YouTube per-device. One **host** phone is the music source
and **streams its audio to client phones over a local link**; every device
renders each chunk at a scheduled instant on a synchronized clock. This is the
proven **Snapcast / AirPlay-2 multi-room model**.

### Verified constraints (researched)
- **Spotify / YouTube / DRM cannot be forwarded on stock Android.**
  `AudioPlaybackCapture` (API 29+) lets the *source* app opt out, and they do.
  Routing through a **browser doesn't help** — Spotify Web & YouTube use
  **Widevine/EME**, forcing a hardware-protected audio path capture can't touch
  (same reason screen-recording Netflix goes black). → **Out of scope.**
- **Playing the app's own local audio files → PCM is fully supported**
  (ExoPlayer/Media3 `TeeAudioProcessor`, or `MediaExtractor`+`MediaCodec`).
- **Offline works:** host creates a hotspot via `WifiManager.startLocalOnlyHotspot()`
  (API 26+), no internet; clients join and reach the host via unicast UDP/TCP.
  Discover the gateway IP at runtime (mDNS/NSD); no custom SSID via public API.
- **Avoid WiFi multicast** (lowest basic rate, no ACK/retransmit → dropouts). Use
  per-client unicast.

### Locked decisions
- **Platform:** Native Android (Kotlin).
- **Audio source (MVP):** local music files; the app *is* the player.
- **Transport (MVP):** Local WiFi + per-client unicast UDP, behind a `Transport`
  interface; host hotspot for offline. **Nearby Connections** added later — same engine.
- **Discovery:** cloud room codes when online (post-MVP), mDNS/NSD offline.
- **Scope:** research + a working MVP proving tight sync across 2–4 phones.

## How the sync engine works
1. **Master clock:** host's `CLOCK_MONOTONIC` is the single source of truth.
2. **Clock-offset estimation (NTP-style 4-timestamp):** `offset = ((t1−t0)+(t2−t3))/2`,
   `delay = (t3−t0)−(t2−t1)`. Keep lowest-delay samples, median-filter, re-sync periodically.
3. **Timestamped chunks:** play-at = `host_now + LATENCY_BUDGET` (~300ms; tune 150–400).
4. **Scheduled render:** client converts play-at to its own clock and renders then;
   host applies the same budget.
5. **Drift correction:** adaptive resampling / single-sample insert-drop to hold buffer depth.

## Audio pipeline
- **Host:** local file → Media3 custom `AudioProcessor` (`TeeAudioProcessor`) taps
  PCM → chunk + timestamp → `Transport`. M1 sends raw PCM; Opus low-delay in M6.
- **Client:** `Transport` → jitter buffer keyed by play-at → `AudioTrack`
  (MODE_STREAM) aligned via `getTimestamp()`. Upgrade to **Oboe** if budget must shrink.

## Module structure
`:app` (UI) · `:sync` (clock math, pure Kotlin) · `:audio` (decode/chunk; jitter
buffer + scheduled render; later Opus + drift) · `:transport` (`Transport` iface +
`WifiUnicastTransport`; later `NearbyConnectionsTransport`). Wire protocol: small
control messages + chunk header — see `api-contracts.md`.

## Milestones
- **M0 — Scaffold:** Android Studio Kotlin project + module skeleton.
- **M1 — Clock sync:** NTP-style offset between two phones; offset stable to a few ms.
- **M2 — Host pipeline:** play local file, extract PCM, chunk + timestamp.
- **M3 — Two-phone sync (THE milestone):** host streams PCM unicast to one client;
  client renders at scheduled play-at. Prove tight sync.
- **M4 — Multi-client + control:** N clients; host UI (pick track, see clients);
  synced play/pause/seek.
- **M5 — Offline + join UX:** `startLocalOnlyHotspot` + NSD + QR join.
- **M6 — Robustness:** Opus low-delay; adaptive-resampling drift correction; buffer tuning.
- **M7 (post-MVP):** `NearbyConnectionsTransport`; cloud room signaling; library/queue + UI polish.

## Verification
1. **Instrumented:** each client logs scheduled vs actual render time
   (`AudioTrack.getTimestamp()`) on the shared clock; inter-device delta target
   <20ms, aim <5ms.
2. **Physical:** phones together, percussive/click track, record all speakers with
   one mic; measure transient offset in Audacity; listen for flam/echo.
3. **Stress:** 10+ min for drift; WiFi congestion to confirm jitter buffer absorbs it.
4. **Build/test:** unit-test `:sync` math; run on 2–4 physical phones (no emulators).

## Open risks
- **Per-device output latency varies** — shared clock handles relative sync, but
  too-tight budgets make slow devices miss deadlines. Measure per-device latency; keep budget generous initially.
- **LocalOnlyHotspot may drop the host's own WiFi/internet** while active — fine
  for local-file MVP; matters for hybrid cloud path later.
- **Phone speakers are quiet** — chaining helps but won't match a real speaker.
- **Nearby Connections needs Google Play Services** — keep WiFi-unicast as the universal fallback.
