# Music Party — Multi-Device Synchronized Playback

> **Always-loaded project context.** Keep this concise. Deep detail lives in
> `.claude/rules/` (loaded as rules) and `.claude/docs/` (referenced on demand).

## What this is

An Android app that turns several phones into one synchronized speaker array.
One **host** phone plays music and streams its audio to **client** phones over a
local link; every device renders each audio chunk at a scheduled instant on a
**shared clock**, so it sounds like a single source — not an echo. Motivating
scenario: nobody brought a speaker, so people chain their phones together.

## Status

- **Stage:** greenfield. No app code yet — this commit establishes project context only.
- **Branch:** `claude/multi-device-music-sync-G9JrT` (develop + push here).
- **Next milestone:** M0 (project scaffold). See Milestones below.
- **Full plan:** `.claude/docs/implementation-plan.md`.

## The core idea (do not re-litigate)

Sync is achieved **not** by minimizing latency but by giving every device the
**same fixed latency budget** anchored to a shared clock. Being a few hundred ms
behind "live" is irrelevant for music; only *relative* alignment between phones
matters. Target: inter-device drift **< 20ms** (aim < 5ms). This is the proven
**Snapcast / AirPlay-2 multi-room** model.

## Locked decisions

| Area | Decision |
|------|----------|
| Platform | Native **Android / Kotlin** (timing control). |
| Audio source (MVP) | **Local music files** — the app is the player. |
| Transport (MVP) | **Local WiFi + per-client unicast UDP**, behind a `Transport` interface. Host can create an offline hotspot via `startLocalOnlyHotspot()`. |
| Transport (later) | **Nearby Connections** `P2P_STAR` for tap-to-join UX — same sync engine. |
| Discovery | mDNS/NSD on the local subnet (offline); cloud room codes when online (post-MVP). |
| Audio over wire | Raw PCM first (~1.4 Mbps, trivial on WiFi); **Opus** low-delay added in M6. |
| Output | `AudioTrack` (MODE_STREAM) + `getTimestamp()`; upgrade to **Oboe** if budget must shrink. |

## Verified constraints — the hard NOs

- **No Spotify / YouTube / DRM forwarding.** Android `AudioPlaybackCapture` lets
  the source app opt out, and they do. A **browser does not help** — Spotify Web
  & YouTube use Widevine/EME, which forces a protected audio path capture can't
  touch (same reason screen-recording Netflix is black). Out of scope, verified.
- **No WiFi multicast** for audio — sent at the lowest basic rate, no
  ACK/retransmit → dropouts. Use **per-client unicast**.
- **Test on real phones.** Emulators cannot validate audio timing. Need 2–4 devices.

## Module map (to be created)

- `:app` — UI. Host: pick file, see clients, play/pause/seek. Client: join + QR scan.
- `:sync` — clock-offset estimator + shared-time utilities. Pure Kotlin, unit-tested.
- `:audio` — host decode→PCM→chunk; client jitter buffer + scheduled renderer; later Opus + drift resampler.
- `:transport` — `Transport` interface + `WifiUnicastTransport` (UDP, hotspot, NSD). Later `NearbyConnectionsTransport`.

## Milestones

`M0` scaffold · `M1` clock sync · `M2` host PCM pipeline · `M3` two-phone sync (the
hard milestone) · `M4` multi-client + control UI · `M5` offline hotspot + NSD + QR join ·
`M6` Opus + drift correction · `M7` Nearby Connections + cloud rooms + UI polish.

## Where to find more

- **System design rules / invariants:** `.claude/rules/architecture.md` *(must-follow)*
- **Coding standards:** `.claude/rules/conventions.md` *(must-follow)*
- **Wire protocol + clock-sync algorithm + transport contract:** `.claude/docs/api-contracts.md`
- **Data models / audio format params:** `.claude/docs/data-models.md`
- **Full implementation plan:** `.claude/docs/implementation-plan.md`

## Dev workflow

- Develop on `claude/multi-device-music-sync-G9JrT`; commit in small, demonstrable steps (per milestone).
- Build/install: `/deploy` (assembles + `adb install` to connected devices).
- Review before pushing: `/review` (focuses on sync/timing/transport correctness).
- Verify sync with the instrumented timing logs **and** a physical click-track recording (see plan §Verification).
