# Coding Conventions

Standards for Music Party. Must-follow. Keep code small, direct, and honest.

## Language & tooling

- **Kotlin** for all app code. Java only if a library forces it.
- Target a modern `compileSdk`/`targetSdk`; `minSdk = 26` (required for
  `startLocalOnlyHotspot`). Record the exact versions in the root Gradle file.
- Gradle with the **Kotlin DSL** (`build.gradle.kts`) and a centralized version
  catalog (`gradle/libs.versions.toml`). No hardcoded dependency versions scattered in modules.
- Format with **ktlint** (or the Kotlin official style). Run before committing.

## Style

- Follow the official Kotlin style guide: 4-space indent, `UpperCamelCase` types,
  `lowerCamelCase` members, `SCREAMING_SNAKE_CASE` consts.
- Prefer immutable `val`; expose `StateFlow`/`Flow`, not mutable state.
- Use coroutines + structured concurrency for async; no raw `Thread` except the
  dedicated real-time audio thread (which is intentional and documented).
- Keep functions short and single-purpose. Extract only when it genuinely clarifies.

## Comments & docs

- **Default to no comments.** Names should explain *what*. Only comment the *why*
  when it's non-obvious — a timing constraint, a workaround, a real-time invariant.
- The audio/sync hot paths are the exception: a one-line note on any non-obvious
  timing or buffer-sizing decision is welcome, because the *why* is subtle there.
- No comments that restate code, reference a task/PR, or say "added for X".

## Error handling

- Validate only at boundaries: user input, network packets, file IO. Treat
  internal module calls as trusted.
- Network input is **untrusted** — bounds-check every decoded packet field
  (lengths, seq numbers, sizes) before use. Never trust a length from the wire.
- Fail soft on the render path: drop/mute a bad or late chunk, never crash the
  audio thread or throw across it.

## Naming for domain concepts (use consistently)

- `hostTimeNanos` / `localTimeNanos` — never ambiguous "time".
- `playAtNanos` — absolute scheduled render instant (host clock).
- `offsetNanos` — client→host clock offset (`localTime = hostTime - offset`).
- `LATENCY_BUDGET_NANOS` — the shared budget constant.
- `seq` — monotonic chunk sequence number.

## Testing

- `:sync` offset math: pure unit tests with synthetic timestamp sequences
  (including reordering and jitter). This is the most test-critical code.
- Protocol encode/decode: round-trip unit tests.
- Real audio sync **cannot** be unit-tested — verify on 2–4 physical phones via
  the instrumented timing logs and the click-track recording method (see plan).
- Never claim sync "works" from a build passing — only from measured device tests.

## Dependencies

- Reuse proven libraries (Media3/ExoPlayer, Oboe, Opus JNI, NSD). Don't reinvent
  codecs or clock sync primitives.
- Each new dependency goes in the version catalog with a one-line justification in
  the PR description.
