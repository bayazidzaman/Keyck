<p align="center">
  <img src="assets/logo/keyck-banner.png" alt="Keyck — Control your Android phone with your PC mouse and keyboard wirelessly" width="100%" />
</p>

<p align="center">
  <strong>Control your Android phone directly with your Windows PC mouse and keyboard — wirelessly, edge to edge, like a dual-monitor setup.</strong>
</p>

<p align="center">
  <a href="LICENSE"><img alt="License: MIT" src="https://img.shields.io/badge/License-MIT-7CE8A4.svg?style=flat-square" /></a>
  <img alt="Platform: Windows & Android" src="https://img.shields.io/badge/Windows_10%2F11_%E2%86%94_Android_10+-5BA8FF.svg?style=flat-square" />
  <img alt="Root & No-Root" src="https://img.shields.io/badge/Mode-Root_%26_No--Root-2DD47E.svg?style=flat-square" />
  <img alt="No Mirroring" src="https://img.shields.io/badge/No_Mirroring_%7C_No_scrcpy-171C26.svg?style=flat-square" />
</p>

---

## What is Keyck?

**Keyck** (*keyboard + click*) is a **free, open-source wireless software KVM** between a **Windows PC** and an **Android phone** sitting beside your monitor.

Push your PC mouse past a chosen screen edge (`Left`, `Right`, `Top`, or `Bottom`) and your cursor immediately crosses onto your physical Android phone screen at the matching height. Click, right-click, scroll, drag, type with your PC keyboard, and sync your clipboard both ways — then push back through the phone's facing edge to return to Windows.

### What Keyck is NOT
- **Not screen mirroring or remote desktop** — your phone screen is never streamed to your PC, and no `scrcpy` is used.
- **Not a second-monitor display extension** — both devices keep showing their own native content.
- **No USB cable required in daily use** — works fully over your local Wi-Fi with mutual-pinned TLS 1.3.

---

## Features

- **Seamless dual-monitor edge crossing** — proportional entry & exit height across all four sides (`Left`, `Right`, `Top`, `Bottom`).
- **PC mouse on phone, keyboard follows cursor** — left/right/middle click, scroll wheel, click-and-drag, modifiers, numpad `0–9` & `.`, and auto screen wake-up when crossing onto a sleeping phone.
- **Symmetric 3-zone edge resistance** — one non-linear slider controls both directions: `Zero` (instant), `Middle` (push + brief hold), and `Max` (strict double-bump with subtle edge glow).
- **Bidirectional text clipboard sync** — PC → Phone automatically on crossing, Phone → PC automatically on returning to PC (with sensitive/password exclusion, 64 KB cap, SHA-256 loop guard, and a simple toggle).
- **One-time QR pairing & zero-loop auto-reconnect** — scan once from the Android app (or tap Allow/Deny), remembered permanently with TLS 1.3 mutual certificate pinning. Zero polling loops — reconnects automatically via mDNS and a single-shot UDP wake beacon.
- **Works both Rooted & Non-Rooted** — Full (Root) mode for native hover, shortcuts, and IME typing; Standard (No Root) mode powered by Android Accessibility.
- **Cursor above notification shade & lock screen** — stays visible over Quick Settings and Lock Screen when Accessibility is active (zero extra CPU/battery).
- **Safe & comfortable on Windows** — standalone single-file `Keyck.exe`, Start with Windows toggle, hidden PC cursor while controlling the phone, 5-layer Android keep-alive, unconditional cursor recovery, and **`Ctrl + Alt + Home`** emergency return anytime.

---

## Screenshots

<p align="center">
  <img src="assets/screenshots/pc-dashboard.png" alt="Keyck Windows Dashboard — Dark UI with visual edge picker, mouse speed, acceleration, symmetric 3-zone edge resistance, and clipboard sync" width="760" />
</p>

<p align="center">
  <img src="assets/screenshots/android-app.png" alt="Keyck Android app — Pairing status, Full (Root) & Standard (No-Root) live mode switcher, and device readiness checklist" width="290" />
  &nbsp;&nbsp;&nbsp;&nbsp;
  <img src="assets/screenshots/android-about.png" alt="Keyck Android app — Quick actions, clipboard sync, and About Keyck card with optional Bangla QR" width="290" />
</p>

---

## Root vs Standard Mode

| Feature | Full (Root) | Standard (No Root) |
|---|---|---|
| Exact edge crossing (both directions) | Yes | Yes |
| Cursor hover effects | Yes | No (Android OS limit) |
| Cursor over notification shade & lock screen | Yes (with Accessibility on) | Yes |
| Auto screen wake-up on crossing | Yes | Yes |
| Left click / Drag / Scroll | Yes | Yes |
| Right click | Native right-click | Long-press (toggleable to Back) |
| Middle click | Native middle-click | Off / Home / Recents |
| Keyboard & shortcuts | Full (use a shortcut-friendly IME like Gboard for `Ctrl+A/C/X/V/Z`; some IMEs such as Ridmik intercept `Ctrl` combos) | Basic text fields + `Ctrl+A/C/X/V` (varies by app) |
| PC → Phone clipboard sync | Automatic on crossing | Automatic on crossing |
| Phone → PC clipboard sync | Automatic on crossing back *(HyperOS: allow Background pop-up)* | Automatic on crossing back *(HyperOS: allow Background pop-up)* |
| Banking / secure screens | Full (when Accessibility is off) | Restricted by Android Accessibility policy |

---

## Install (No Coding Needed)

### 1. Windows PC
1. Download the latest standalone **`Keyck.exe`** from [GitHub Releases](https://github.com/bayazidzaman/Keyck/releases). (No `.NET` install required.)
2. Run `Keyck.exe` — it lives quietly in your system tray and can start automatically with Windows.

### 2. Android Phone
1. Download and install the latest **`keyck-android-v1.0.0.apk`** from [GitHub Releases](https://github.com/bayazidzaman/Keyck/releases).
2. Grant **Display over other apps** permission.
3. **For Standard (No Root) mode:** Open **Settings → Accessibility → Keyck** and enable it. *(On Android 13+, sideloaded apps may require **App Info → ⋮ → Allow restricted settings** first.)*
4. **For Full (Root) mode:** Install `android/magisk/service.sh` to `/data/adb/service.d/keyck-daemon.sh` (`chmod 755`) and `keyck-daemon.jar` to `/data/adb/keyck/`.
5. **Recommended for Xiaomi / HyperOS / MIUI:**
   - Enable **Autostart**.
   - Set **Battery → No restrictions** (one-tap button inside the app).
   - Allow **Other permissions → Display pop-up windows while running in the background** (for automatic Phone → PC clipboard sync).
   - Optionally lock Keyck in Recents.

### 3. Pair Once
- Click **Pair Phone (QR)** on the PC dashboard and scan the QR code from inside the Keyck Android app.
- That's it! Future connections happen automatically over your local Wi-Fi — no typing IPs or PINs.

### Emergency Return
Press **`Ctrl + Alt + Home`** at any time to immediately return mouse and keyboard control to your PC.

---

## FAQ

**Does Keyck need root?**  
No. Standard mode works on unrooted Android phones using Accessibility. Root is optional for the Full experience (hover effects, native right-click, full keyboard/IME shortcuts).

**Does it work without a USB cable?**  
Yes. Daily use is 100% wireless over your local Wi-Fi.

**Is it free and open source?**  
Yes — Keyck is completely free, MIT-licensed, with no locked features, no subscriptions, and no cloud servers.

**Why didn't `Ctrl+A` / `Ctrl+C` / `Ctrl+V` work on my phone in Full mode?**  
Some third-party keyboard apps (for example, Ridmik Keyboard) intercept hardware `Ctrl` shortcuts before they reach the app. Using Gboard (which also supports Bangla phonetic typing) fixes `Ctrl+A/C/X/V/Z` immediately.

**Are my keystrokes and clipboard safe?**  
Yes. All traffic is encrypted with mutual-pinned TLS 1.3 between your paired devices only. Sensitive/password-marked clipboard entries are automatically skipped. See [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md).

---

## Support / Donate (Optional)

Keyck is **100% free** with zero locked features. If Keyck saves you time and you'd like to support development, optional donations are welcome via **Bangla QR** — when scanning, verify merchant **kothbel** (**Bayazid Zaman · Keyck**):

<p align="center">
  <img src="assets/donate/bkash-merchant-qr.png" alt="Bangla QR — Bayazid Zaman / Keyck (kothbel)" width="220" />
</p>

<p align="center">
  <strong>Bayazid Zaman · Keyck</strong><br />
  <sub>Merchant name shown in app: kothbel · Purely optional — thank you for using Keyck!</sub>
</p>

---

## Building from Source

### Windows PC (.NET 8 SDK)
```powershell
dotnet build pc/Keyck.sln -c Release

# Standalone single-file win-x64 executable (no .NET runtime needed):
dotnet publish pc/Keyck.Pc/Keyck.Pc.csproj `
  -c Release -r win-x64 --self-contained true `
  -p:PublishSingleFile=true `
  -p:IncludeNativeLibrariesForSelfExtract=true `
  -p:DebugType=none `
  -o publish/pc
```

### Android (JDK 17 + Android SDK 35)
```powershell
powershell -ExecutionPolicy Bypass -File android/build.ps1
```

## Architecture & Docs

- `pc/Keyck.Protocol` — Binary framing, packet codec, and `VK_*` → Android `KEYCODE_*` map.
- `pc/Keyck.Pc` — WinForms dashboard, low-level hooks, raw input deltas, edge state machine, mutual-TLS client, mDNS + UDP wake listener, cursor hider, clipboard sync.
- `android/daemon` — Tiny privileged input daemon (`app_process`, UID 0) with `SO_PEERCRED` peer UID verification.
- `android/app` — Kotlin UI + Java core (`KeyckService`, `SessionManager`, `CursorOverlay`, `ClipboardSyncManager`, `CertStore`, `MdnsAdvertiser`, pluggable `InputBackend`).
- [docs/protocol.md](docs/protocol.md) · [docs/THREAT_MODEL.md](docs/THREAT_MODEL.md) · [CONTRIBUTING.md](CONTRIBUTING.md)

---

## License & Name Policy

Released under the [MIT License](LICENSE) — **Copyright (c) 2026 Bayazid Zaman**.

You are free to use, study, modify, and redistribute the code under the MIT License. However, the **Keyck** name and logo belong to the original project — if you publish a fork or modified version, please give it a different name and icon so users aren't confused.
