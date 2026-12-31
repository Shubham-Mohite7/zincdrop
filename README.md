<div align="center">

<img src="assets/banner.svg" alt="ZincDrop Banner" width="100%" />

<br />
<br />

<p>
  <a href="https://github.com/Shubham-Mohite7/zincdrop/releases/latest">
    <img src="https://img.shields.io/github/v/release/Shubham-Mohite7/zincdrop?style=for-the-badge&label=Latest%20APK&color=FFFFFF&labelColor=141418" alt="Latest Release" />
  </a>
  <a href="https://github.com/Shubham-Mohite7/zincdrop/actions/workflows/build-apk.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/Shubham-Mohite7/zincdrop/build-apk.yml?branch=main&style=for-the-badge&label=Build&color=30D158&labelColor=141418" alt="Build Status" />
  </a>
  <a href="https://github.com/Shubham-Mohite7/zincdrop/stargazers">
    <img src="https://img.shields.io/github/stars/Shubham-Mohite7/zincdrop?style=for-the-badge&color=FFD60A&labelColor=141418" alt="GitHub Stars" />
  </a>
  <img src="https://img.shields.io/badge/Android-10--17%20(API%2029--37)-30D158?style=for-the-badge&logo=android&logoColor=30D158&labelColor=141418" alt="Android 10 to 17" />
  <img src="https://img.shields.io/badge/Rust-arm64--v8a-FFFFFF?style=for-the-badge&logo=rust&logoColor=FFFFFF&labelColor=141418" alt="Rust arm64-v8a" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-Ask%20First-FF453A?style=for-the-badge&labelColor=141418" alt="Ask First License" />
  </a>
</p>

<h3>Direct Android-to-Android File Sharing.<br />Built with Kotlin, Jetpack Compose, Wi-Fi Direct, and Rust.</h3>

<p>
  <a href="https://github.com/Shubham-Mohite7/zincdrop/releases/latest"><b>Download APK</b></a>
  ·
  <a href="#features"><b>Features</b></a>
  ·
  <a href="#architecture"><b>Architecture</b></a>
  ·
  <a href="#security-model"><b>Security</b></a>
  ·
  <a href="#build-locally"><b>Build from Source</b></a>
</p>

<sub>If you like the engineering behind ZincDrop, consider giving it a star on GitHub.</sub>

</div>

---

## Why ZincDrop?

Most Android file-sharing apps rely on home Wi-Fi routers, cloud relays, accounts, heavy runtimes, or push bytes across slow JVM/JNI bridges.

ZincDrop pairs two phones **directly over Wi-Fi Direct (5 GHz with Auto fallback)** and hands raw Android file descriptors (`detachFd()`) straight into a **native Rust transfer engine**, keeping file bytes completely out of Kotlin memory while encrypting every chunk in flight.

| Capability | Typical LAN / Cloud Apps | ZincDrop |
| :--- | :--- | :--- |
| **Network Requirement** | Shared router, hotspot, or internet | **Direct Wi-Fi Direct link (zero router, zero internet)** |
| **Pairing Options** | Single flow or manual IP entry | **Nearby Device Search (No QR) or Instant QR Scan** |
| **Data Path** | JVM heap copies across HTTP/WebSocket | **Zero-copy `detachFd()` directly into Rust (`tokio` + `socket2`)** |
| **Key Exchange & Cipher** | Cleartext LAN HTTP or fixed TLS | **QR 256-bit key or Ephemeral X25519 ECDH + AES-256-GCM** |
| **Verification & Resume** | Post-hoc size check or restart from zero | **Streaming BLAKE3 verification + manifest-scoped chunk resume** |
| **Security PIN** | Rarely supported | **Optional 4 to 6 digit constant-time BLAKE3 PIN challenge** |
| **APK Size** | 25 to 90+ MB | **7.2 MB** R8-minified APK (`3.1 MB` Rust `arm64-v8a` library) |

---

## Features

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>Nearby Search or QR Pairing</h3>
      Tap <b>Receive</b> to go live silently on the radar without popup clutter. Senders can find your phone by <b>Device Name</b> via Wi-Fi Direct DNS-SD (<code>_zincdrop._tcp</code>) with no QR scan, or scan the optional 5 GHz QR code in one step.
    </td>
    <td width="50%" valign="top">
      <h3>Native Rust Transfer Engine</h3>
      Powered by <code>tokio</code>, <code>socket2</code>, <code>aws-lc-rs</code>, <code>blake3</code>, and <code>uniffi</code>. Interfaces are bound directly via <code>SO_BINDTODEVICE</code> + local P2P IP so cellular or home Wi-Fi never hijacks P2P routing.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>Optional PIN Security</h3>
      Enable a 4 to 6 digit <b>Security PIN</b> in Settings. Verified cryptographically via a constant-time BLAKE3 challenge-response before any transfer prompt or disk write happens.
    </td>
    <td width="50%" valign="top">
      <h3>Continuous Receive &amp; Resume</h3>
      One persistent TCP listener stays online across back-to-back transfers. Small files pack together under <code>256 KiB</code>, while large files stream in parallel with bounded queues and chunk-level resume.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>Product-First UX</h3>
      Starts with a deep-space warp splash screen with precision-synced haptics, flowing into an OLED black monochrome UI with ambient stars, shooting stars, History with 1-tap file open, and custom SAF Save Location.
    </td>
    <td width="50%" valign="top">
      <h3>Zero-Token In-App Updates</h3>
      Monotonically versioned CI releases signed with a permanent release keystore. Check, verify SHA-256 + signature compatibility, and install updates directly inside <b>Settings &gt; Software Update</b> while preserving all app data.
    </td>
  </tr>
</table>

---

## Architecture

```mermaid
flowchart LR
    subgraph Sender["Sender Device"]
        SUI["Kotlin + Compose UI<br/>Media / Docs / Folder · Nearby &amp; QR"]
        SFD["ContentResolver.openFileDescriptor().detachFd()"]
        SRUST["Rust Engine (zincdrop_core)<br/>X25519 · AES-256-GCM · BLAKE3 · SO_BINDTODEVICE"]
        SUI --> SFD --> SRUST
    end

    subgraph Link["Direct Wi-Fi Direct Link (5 GHz / Auto)"]
        TCP["1 to 2 Parallel TCP Streams<br/>Packed Small Files · 1 to 2 MB Encrypted Chunks"]
    end

    subgraph Receiver["Receiver Device"]
        RRUST["Rust ReceiveSession<br/>Persistent Listener · PIN Verify · Consent · Resume"]
        RFD["POSIX Staging + BLAKE3 Verify"]
        RUI["MediaStore Downloads/ZincDrop<br/>or Custom SAF Folder + History"]
        RRUST --> RFD --> RUI
    end

    SRUST <--> TCP <--> RRUST
```

| Layer | Responsibility | Stack |
| :--- | :--- | :--- |
| **Android Shell** | Monochrome starfield UI, splash haptics, permissions, Wi-Fi Direct DNS-SD &amp; QR pairing, foreground service, OTA updater | Kotlin, Jetpack Compose, Material 3, CameraX, ZXing |
| **FFI Bridge** | Strongly typed UniFFI objects (`ReceiveSession`, `TransferListener`, `PinInputProvider`, `ReceiveConsentProvider`) | UniFFI (`0.33.0`) + JNA |
| **Transfer Engine** | Async sockets, P2P interface binding, X25519 ECDH, HKDF-SHA256, AES-256-GCM, BLAKE3, bounded pools, resume store | Rust, `tokio`, `socket2`, `aws-lc-rs`, `blake3` |

---

## Security Model

- **Dual key establishment:** QR pairing exchanges a 256-bit random session key optically; QR-less nearby pairing negotiates a fresh forward-secret **X25519** ephemeral session key via **HKDF-SHA256**.
- **Per-stream, per-direction keys:** Each stream derives isolated sending and receiving keys with strictly monotonic 96-bit nonces under **AES-256-GCM** (zero nonce reuse).
- **Zero-cleartext PIN verification:** When enabled, the receiver's 4 to 6 digit PIN is proved over the encrypted channel using a 16-byte random challenge and constant-time **BLAKE3** verification (`verify_slices_are_equal`).
- **End-to-end integrity:** Streaming **BLAKE3** checksums verify every received file before publishing from staging storage.
- **Untrusted metadata protection:** Path traversal (`..`), absolute paths, backslashes, control characters, and drive prefixes are rejected; free disk space is validated upfront; and no bytes are written without explicit user acceptance.

---

## Permissions

Permissions are requested only when you invoke an action that needs them, with clear explanations and Settings recovery on denial:

| Android Version | Permission | Purpose |
| :--- | :--- | :--- |
| **Android 13+ (API 33+)** | `NEARBY_WIFI_DEVICES` | Discover nearby receivers and manage Wi-Fi Direct links (`neverForLocation`) |
| **Android 17+ (API 37+)** | `ACCESS_LOCAL_NETWORK` | Open direct local TCP sockets between paired phones |
| **Android 12 and older** | `ACCESS_FINE_LOCATION` | OS requirement for Wi-Fi Direct peer discovery (never stored or transmitted) |
| **All versions** | `CAMERA` | Optional QR code pairing with torch support |
| **All versions** | `POST_NOTIFICATIONS` / `FOREGROUND_SERVICE_DATA_SYNC` | Keep background transfers alive with live speed and an instant Stop action |
| **Android 8+ (In-App Update)** | `REQUEST_INSTALL_PACKAGES` | Install verified release updates in place |
| **All versions** | `VIBRATE` | Synced splash choreography and UI haptics |

---

## Project Layout

```text
zincdrop/
├── .github/
│   ├── ISSUE_TEMPLATE/               # Structured bug report & feature request forms
│   └── workflows/build-apk.yml       # Tests, Rust cross-build, signed R8 APK, GitHub Release + version.json
├── assets/
│   ├── banner.svg                    # Repository hero artwork
│   └── logo.svg                      # Monochrome geometric brand mark
├── app/                              # Android app (Kotlin, Jetpack Compose, Material 3)
│   └── src/main/java/com/example/zincdrop/
│       ├── SplashActivity.kt         # Deep-space starfield splash + synced haptics
│       ├── engine/
│       │   ├── AppUpdater.kt         # Tokenless GitHub Releases checker + SHA-256 / cert verifier
│       │   ├── EngineBridge.kt       # Persistent ReceiveSession, detachFd(), MediaStore & SAF writer
│       │   ├── Phase4Features.kt     # SAF folder tree scanner
│       │   └── TransferHistoryStore.kt # Preferences, PIN state, save location, transfer history
│       ├── model/                    # ZD1 QR pairing codec
│       ├── p2p/                      # Wi-Fi Direct controller, DNS-SD nearby discovery, OS iface lookup
│       ├── permissions/              # Android 10 to 17 runtime permission helper
│       ├── qr/                       # ZXing QR code generator
│       ├── service/                  # Foreground dataSync service with instant Stop action
│       └── ui/                       # Minimal starfield, shooting stars, radar, scanner, Settings
├── rust/                             # Native Rust engine (zincdrop_core)
│   └── src/
│       ├── crypto.rs                 # X25519 ECDH, HKDF-SHA256, AES-256-GCM, BLAKE3 PIN proofs
│       ├── error.rs                  # UniFFI-bridged typed error variants
│       ├── protocol.rs               # Framed wire protocol, path sanitization, small-file packing
│       ├── resume.rs                 # Manifest-scoped chunk resume store
│       ├── socket.rs                 # SO_BINDTODEVICE + keepalive + cancellable async connect/accept
│       ├── speed_test.rs             # Multi-stream throughput test core
│       └── transfer.rs               # Concurrent multi-stream FD transfer engine
├── scripts/build-rust.sh             # Cross-compiles arm64-v8a .so and generates UniFFI Kotlin bindings
└── SECURITY.md                       # Vulnerability disclosure and crypto overview
```

---

## Build Locally

**Requirements:** JDK 17 · Android SDK (`compileSdk 37.1`, `build-tools 37.0.0`, `ndk 29.0.14206865`, `cmake 3.31.6`) · Rust stable (`aarch64-linux-android`) · `cargo-ndk`

```bash
# 1. Verify Rust formatting, strict Clippy lints, and unit tests
cd rust
cargo fmt --check && cargo clippy --lib -- -D warnings && cargo test --lib
cd ..

# 2. Cross-compile arm64-v8a native library and regenerate UniFFI Kotlin bindings
./scripts/build-rust.sh

# 3. Build the R8-minified release APK (optionally pass custom versionCode / versionName)
./gradlew assembleRelease --no-daemon
```

---

## Automated Releases

Every merge to `main`:
1. Runs all Rust unit tests and rebuilds the `arm64-v8a` native engine via `cargo-ndk`.
2. Assigns monotonically increasing `versionCode` and `versionName` (`v0.1.<run_number>`, or tag semver on `v*` tags).
3. Signs the R8-minified APK using the permanent CI release keystore so in-app updates preserve app data across upgrades.
4. Publishes the APK, `SHA256SUMS.txt`, and `version.json` to [GitHub Releases](https://github.com/Shubham-Mohite7/zincdrop/releases).

---

<div align="center">

### License

**All Rights Reserved (Ask First).** You are welcome to inspect the code and download official releases.  
Before copying, modifying, sharing, or distributing any part of ZincDrop, please request written permission from **Shubham Mohite** (`mohite.exe@gmail.com`).  
See [LICENSE](LICENSE) and [SECURITY.md](SECURITY.md) for details.

<sub>Built with Kotlin, Jetpack Compose, and Rust.</sub>

</div>
