# Keyck — Threat Model & Security Design

Keyck handles remote mouse, keyboard, and clipboard input over a local Wi-Fi network. Its design follows one guiding rule: **strong authentication once at pairing/connection time, zero overhead in the per-mouse-move path.**

---

## 1. Security Goals

1. **Only paired devices can connect.** No other device on the same LAN can send mouse, keyboard, or clipboard data to the phone, or masquerade as the phone to the PC.
2. **Confidentiality & integrity in transit.** Keystrokes, mouse events, and clipboard text are encrypted end-to-end between PC and phone.
3. **Zero accidental privilege escalation on the phone.** Untrusted apps on the Android device must not be able to connect to the root input daemon.
4. **No stuck input on failures.** Lost packets, disconnects, mode switches, or crashes must never leave the PC cursor trapped or keys/buttons stuck down.
5. **Sensitive clipboard protection.** Password-manager/sensitive entries are never synced over the network.

---

## 2. Implemented Protections

| Layer | Mechanism |
|---|---|
| **Transport** | Mutual-authenticated **TLS 1.3** (with TLS 1.2 fallback) using ECDSA P-256 certificates pinned by SHA-256 fingerprint on both sides. |
| **Pairing (Primary)** | PC displays a short-lived (**120 s**), **single-use** QR code containing the PC certificate fingerprint and one-time secret. Phone verifies both secret and TLS peer certificate before pinning permanently. |
| **Pairing (Fallback)** | Allow/Deny prompt on the phone with a **30 s** auto-deny timeout and **60 s** cooldown per unknown PC to prevent prompt spam. |
| **Connection Direction** | PC always initiates TLS to the phone, so no Windows Firewall inbound rule is required. |
| **mDNS Discovery** | Announcements carry only a short fingerprint prefix and paired flag. Fingerprint mismatches are rejected silently without prompting. |
| **Root Daemon IPC** | `@keyck_input_daemon` abstract Unix socket verifies peer UID **once at connect time** via `SO_PEERCRED`, accepting only the dynamically resolved `com.keyck.android` UID, root (`0`), or shell (`2000`, dev/testing). |
| **PC Cursor Safety** | `WH_MOUSE_LL` + `WM_INPUT` swallow/delta model (no `ClipCursor(1×1)` lock). Unconditional `ClipCursor(NULL)` + `SPI_SETCURSORS` recovery runs on startup, return, emergency hotkey, lock/sleep, exit, and unhandled exception. |
| **State Desync Safety** | Forgiving heartbeat watchdog (`250 ms` ping, `2 s` phone release, `3 s` PC return), explicit `RETURN_PC` on backend swap and missing-overlay guard, and `500 ms` (2-heartbeat) state reconciliation. |
| **Clipboard Privacy** | Text-only, capped at 64 KB UTF-8, SHA-256 echo loop guard. Skips Windows `ExcludeClipboardContentFromMonitorProcessing` / `CanIncludeInClipboardHistory = 0` and Android 13+ `ClipDescription.EXTRA_IS_SENSITIVE`. |

---

## 3. Trust Boundaries & Out-of-Scope Threats

Keyck is designed for **personal paired devices on a local network**. It explicitly does **not** defend against:

- A compromised Windows PC or malware already running under the user's Windows account.
- An attacker who already holds root (`UID 0`) on the Android phone.
- Physical access to an unlocked PC or phone during the 120-second QR pairing window.
- OS-level Android Accessibility warnings (some banking apps warn or block while any AccessibilityService is enabled; users in Standard mode can toggle it off anytime).
- Clipboard contents that an app copies *without* marking them sensitive.

---

## 4. Reporting Vulnerabilities

Please open a private security report or issue describing the reproduction steps, affected component (PC / Android / Daemon), and OS version. Do not include personal certificates, pairing tokens, or local IP logs.
