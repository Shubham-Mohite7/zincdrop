# Changelog

All notable changes to ZincDrop are documented in this file.

## Unreleased

- Highlighted the native Rust transfer and crypto engine (`tokio`, `socket2`, `aws-lc-rs`, `blake3`, `uniffi`) across repository documentation and `.gitattributes` (`linguist-generated` for UniFFI bindings).
- Added `.github/workflows/quality.yml` (`cargo fmt --check`, `cargo clippy --lib -- -D warnings`, `cargo test --lib`, and Gradle wrapper validation) plus `cargo clippy` enforcement in APK release builds.
- Configured grouped Dependabot weekly updates (`cargo`, `gradle`, `github-actions`) and branch protection on `main`.
- Upgraded community and security documentation (`CODE_OF_CONDUCT.md`, `CONTRIBUTING.md`, `SECURITY.md`) alongside canonical MIT licensing.

## v0.1.80+ (UI Polish & Automated Quality)

### Changed
- **Live Animated Wi-Fi Search Radar:** Replaced the static center circle (which previously turned solid white when receiving) with an obsidian hub, rotating radar search sweep, staggered wave ripples, and sequentially animated Wi-Fi signal waves.
- **Context-Aware Button Highlighting:** Tapping **Receive** now highlights the active **Receiving** pill with a subtle emerald border and pulsing status dot instead of leaving **Send** bright white; tapping **Receiving** opens the QR sheet directly with a dedicated `QrCode` vector icon.
- **Cleaner Settings & Updater:** Removed the extra `Install APK File` button from Software Update and removed bracketed build numbers from version strings.
- **Toolchain Upgrades:** Updated Gradle wrapper (`9.9.4`), Android Gradle Plugin (`9.5.3`), Kotlin (`2.5.0`), and JNA (`5.19.1`).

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
