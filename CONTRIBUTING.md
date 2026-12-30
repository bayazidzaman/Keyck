# Contributing to Keyck

Thank you for your interest in Keyck!

## Core Principles

1. **Usability first:** Never add latency, stutter, or repeated prompts to the mouse/keyboard input path. Security checks happen once at pairing/connect time.
2. **No screen mirroring / no scrcpy / no USB required in daily use.**
3. **Zero hardcoded personal data:** Never commit IPs, device names, serials, certificates, keys, `config.json`, or `local.properties`.
4. **Honest limitations:** If an Android OS restriction prevents a feature (e.g., Standard-mode typing or background clipboard reads), document it plainly rather than shipping fragile hacks.

## Project Layout

- `pc/Keyck.Protocol` — Wire protocol & keycode map (keep synchronized with `android/app/.../ProtocolCodec.java`).
- `pc/Keyck.Pc` — Windows tray app & dark dashboard.
- `android/daemon` — Privileged input daemon (keep tiny and zero-dependency).
- `android/app` — Android companion app (Kotlin UI + Java core).

## Before Opening a PR

1. Build both sides cleanly:
   - `dotnet build pc/Keyck.sln -c Release` (0 warnings, 0 errors).
   - `powershell -ExecutionPolicy Bypass -File android/build.ps1` (`BUILD SUCCESSFUL`).
2. Test on real Windows + Android hardware if modifying input, edge crossing, pairing, or clipboard paths:
   - Edge resistance (`Zero`, `Middle`, `Max` double-bump) in both directions.
   - Live mode switching (`Full ↔ Standard`) while controlling the phone.
   - Emergency return (`Ctrl + Alt + Home`) and hard-kill cursor freedom.
3. Update `docs/protocol.md` for any wire-format change.
