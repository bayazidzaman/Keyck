# Keyck v1.0.0 — First Public Release

Move your Windows PC mouse straight onto your Android phone sitting beside your monitor — no screen mirroring, no `scrcpy`, and no USB cable in daily use.

## Highlights

- **Dual-monitor edge crossing** on `Left`, `Right`, `Top`, or `Bottom` edge with proportional entry/exit height.
- **One-time QR pairing & zero-loop auto-reconnect** over mutual-pinned **TLS 1.3** (with Allow/Deny fallback).
- **Symmetric 3-zone edge resistance** — single slider for both directions: `Zero` (instant), `Middle` (push + brief hold), and `Max` (strict double-bump with subtle edge glow).
- **Two modes on Android:**
  - **Full (Root):** Real mouse hover, left/right/middle click, scroll, drag, full shortcuts, and native keyboard/IME input.
  - **Standard (No Root):** Accessibility gestures (tap, long-press/back, drag, scroll), basic typing, and `Ctrl+A/C/X/V`.
- **Two-way text clipboard sync** (PC → Phone on crossing, Phone → PC on returning to PC; skips password/sensitive entries, 64 KB cap, SHA-256 loop guard, toggleable).
- **Auto screen wake-up** when crossing onto a locked/sleeping phone, plus **cursor visible above notification shade & lock screen** (when Accessibility is enabled).
- **Reliable numpad `0–9` & `.`**, smart contextual buttons, 5-layer non-root background keep-alive, zero-tick idle watchdog, Start with Windows, hidden PC cursor while controlling the phone, and **`Ctrl + Alt + Home`** emergency return.

## Downloads

- **`Keyck.exe`** — Standalone Windows 10/11 (x64) executable (no `.NET` install needed).
- **`keyck-android-v1.0.0.apk`** — Android 10+ companion app.
- *(Optional for Full/Root mode)* `keyck-daemon.jar` + `android/magisk/service.sh`.

## Known Honest Notes

- **Xiaomi / HyperOS / MIUI:** Enable **Autostart**, **Battery → No restrictions**, and **Display pop-up windows while running in the background** for best background survival and Phone → PC clipboard sync.
- **Hardware `Ctrl` shortcuts in Full mode:** Use a shortcut-friendly keyboard such as Gboard (some third-party keyboards like Ridmik swallow `Ctrl` combinations).
- **Standard mode typing:** Basic text fields only; for perfect typing, use Full mode (root).

## Support

Keyck is completely free and MIT-licensed. Optional donations via Bangla QR are available in the README (`Bayazid Zaman · Keyck`, merchant: `kothbel`).
