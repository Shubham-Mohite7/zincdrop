# Changelog

All notable changes to ZincDrop are documented in this file.

## Unreleased

- Switched repository to the **MIT License**.
- Added community documentation (`CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SECURITY.md`, `SUPPORT.md`, and issue/PR templates).
- Upgraded repository presentation with custom OLED starfield SVG hero banner and updated architecture diagrams.

## v0.1.46+ (Public Releases & OTA Era)

### Added
- **Nearby Device Discovery (No QR):** Wi-Fi Direct DNS-SD (`_zincdrop._tcp`) discovery by custom Device Name with ephemeral X25519 ECDH + HKDF-SHA256 key agreement.
- **Optional Security PIN:** Configurable 4 to 6 digit PIN verified via constant-time BLAKE3 challenge-response without transmitting the raw PIN.
- **Tokenless In-App Updates:** Automatic and manual update checking against public GitHub Releases, SHA-256 + signing certificate verification, and in-place installation preserving app data.
- **Custom Save Location:** Pick any SAF folder (`OpenDocumentTree`) under Settings or reset back to `Downloads/ZincDrop`.
- **Transfer History:** Persistent history log with 1-tap open for received files.
- **Monochrome Starfield UI:** OLED black Apple-inspired UI with subtle breathing stars, occasional shooting stars, live continuous home Wi-Fi radar, and deep-space splash choreography with synced haptics.

### Fixed
- **P2P Socket Routing:** Bound Rust client sockets via `SO_BINDTODEVICE` and local P2P IPv4 with retry fallback and interface readiness polling to prevent `192.168.49.1` timeouts when regular Wi-Fi or cellular is active.
- **Continuous Receive Mode:** Replaced one-shot accept with persistent `ReceiveSession` so receivers stay online across unlimited back-to-back transfers without popping up an intrusive QR modal.
- **Multi-Stream & Resume Reliability:** Fixed concurrent worker stream accepts, manifest-scoped resume state, and POSIX staging with MediaStore / FileProvider fallback.

## v0.1.0 (Initial Core Engine)

- Built native Rust transfer core (`tokio`, `socket2`, `aws-lc-rs`, `blake3`, `uniffi`) for `arm64-v8a`.
- Implemented Wi-Fi Direct 5 GHz group creation (`DIRECT-ZD-...`) with Auto band fallback and QR pairing (`ZD1`).
- Implemented `detachFd()` zero-copy transfers, small-file packing (`< 256 KiB`), AES-256-GCM encryption, BLAKE3 verification, chunk resume, and foreground service support.
