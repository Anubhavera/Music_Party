---
description: Review the current diff for Music Party correctness (sync, timing, transport, threading)
argument-hint: "[optional: focus area, e.g. 'transport' or 'clock sync']"
allowed-tools: Bash(git diff:*), Bash(git status), Bash(git log:*), Read, Grep, Glob
---

Review the **uncommitted + branch** changes for correctness, with emphasis on the
things that make or break this project. Optional focus from the user: $ARGUMENTS

Current diff:
!`git diff HEAD`

Branch commits not on main:
!`git log --oneline origin/main..HEAD 2>/dev/null || git log --oneline -10`

Review against the project's invariants in `.claude/rules/architecture.md` and
`.claude/rules/conventions.md`. Prioritize, in order:

1. **Sync correctness (highest priority).**
   - Is `System.nanoTime()` (CLOCK_MONOTONIC) used for all scheduling? Flag any
     use of wall-clock time (`currentTimeMillis`) for timing.
   - Do clients compute a per-client offset and schedule to `playAtNanos`, rather
     than playing on arrival or chasing/catching up?
   - Is the common `LATENCY_BUDGET` applied identically on host and clients?
   - Is drift correction sample-level (resample / insert-drop), not large jumps?

2. **Transport.** Unicast (not multicast/broadcast) for audio? Gateway IP
   discovered at runtime (not hardcoded)? No concrete transport imported above
   `:transport`? Nearby Connections kept optional, not a hard dependency?

3. **Threading.** Audio render thread never blocked on IO/allocation? Network
   receive off the audio thread? UI not touching socket/audio threads directly?

4. **Untrusted input.** Every field decoded from the wire bounds-checked before
   use? Render path fails soft (drop/mute), never crashing the audio thread?

5. **General correctness & conventions.** Module-boundary violations, missing
   tests for `:sync` math, needless comments, dependency hygiene.

Report findings grouped by severity (blocker / should-fix / nit) with
`file:line` references. Be specific and honest; say so if the diff looks correct.
Do not modify files — this is review only.
