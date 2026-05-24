---
description: Build the debug APK and install it on all connected Android devices for sync testing
argument-hint: "[optional: gradle module, defaults to :app]"
allowed-tools: Bash(./gradlew:*), Bash(adb devices:*), Bash(adb install:*), Bash(adb shell:*)
---

Build and deploy Music Party to connected phones for real-device sync testing.
Optional module override: $ARGUMENTS (defaults to `:app`).

This project's "deploy" means **install the debug build on every connected
phone** — sync can only be validated on 2+ physical devices, never an emulator.

Steps:

1. List connected devices and confirm there are at least two for a meaningful
   sync test:
   !`adb devices -l`

2. If no Gradle wrapper exists yet (greenfield / pre-M0), stop and report that
   the project hasn't been scaffolded — do not attempt to build.

3. Otherwise assemble the debug APK:
   `./gradlew :app:assembleDebug` (or the module from $ARGUMENTS).

4. Install on **all** connected devices (use `adb -s <serial> install -r` per
   device so the same build lands on every phone).

5. Report: which devices got the build, the APK path, and a reminder to start
   the **host** role on one phone and **client** on the others, then run the
   click-track verification (see the implementation plan §Verification).

If a build or install fails, surface the exact error and the failing device —
do not silently continue. Never use `--no-verify`-style bypasses.
