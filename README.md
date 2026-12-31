<div align="center">

<img src="assets/banner.svg" alt="ZincDrop Banner" width="100%" />

<br />
<br />

<p>
  <a href="https://github.com/Shubham-Mohite7/zincdrop/releases/latest">
    <img src="https://img.shields.io/github/v/release/Shubham-Mohite7/zincdrop?style=for-the-badge&label=Latest%20APK&color=FFFFFF&labelColor=141418" alt="Latest Release" />
  </a>
  <a href="https://github.com/Shubham-Mohite7/zincdrop/actions/workflows/build-apk.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/Shubham-Mohite7/zincdrop/build-apk.yml?branch=main&style=for-the-badge&label=APK%20Build&color=30D158&labelColor=141418" alt="APK Build Status" />
  </a>
  <a href="https://github.com/Shubham-Mohite7/zincdrop/actions/workflows/quality.yml">
    <img src="https://img.shields.io/github/actions/workflow/status/Shubham-Mohite7/zincdrop/quality.yml?branch=main&style=for-the-badge&label=Rust%20CI&color=30D158&labelColor=141418" alt="Code Quality Status" />
  </a>
  <a href="https://github.com/Shubham-Mohite7/zincdrop/stargazers">
    <img src="https://img.shields.io/github/stars/Shubham-Mohite7/zincdrop?style=for-the-badge&color=FFD60A&labelColor=141418" alt="GitHub Stars" />
  </a>
  <img src="https://img.shields.io/badge/Engine-Rust%20arm64--v8a%20(3.1%20MB)-FFFFFF?style=for-the-badge&logo=rust&logoColor=FFFFFF&labelColor=141418" alt="Rust arm64-v8a" />
  <img src="https://img.shields.io/badge/Android-10--17%20(API%2029--37)-30D158?style=for-the-badge&logo=android&logoColor=30D158&labelColor=141418" alt="Android 10 to 17" />
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-MIT-30D158?style=for-the-badge&labelColor=141418" alt="MIT License" />
  </a>
</p>

<h3>Rust-Powered Android-to-Android File Sharing.<br />Zero-copy <code>detachFd()</code> networking and cryptography in Rust, wrapped in an OLED Jetpack Compose UI.</h3>

<p>
  <a href="https://github.com/Shubham-Mohite7/zincdrop/releases/latest"><b>Download APK</b></a>
  ·
  <a href="#the-rust-advantage"><b>The Rust Advantage</b></a>
  ·
  <a href="#features"><b>Features</b></a>
  ·
  <a href="#architecture"><b>Architecture</b></a>
  ·
  <a href="#security-model"><b>Security</b></a>
  ·
  <a href="#build-locally"><b>Build from Source</b></a>
</p>

<sub>If you appreciate systems-level Rust running natively on Android, consider starring the repository.</sub>

</div>

---

## The Rust Advantage

Most Android file-sharing apps push file payloads through JVM/Kotlin streams, allocate repeatedly on the managed heap, rely on shared Wi-Fi routers or cloud relays, and bloat to 30 to 90 MB.

**ZincDrop puts Rust in complete control of the data plane.** Kotlin handles only Android UI, permissions, ContentResolver URIs, and Wi-Fi Direct group setup, then passes raw Linux file descriptors (`detachFd()`) straight into `zincdrop_core` (`arm64-v8a`, `3.1 MB`).

- **True Zero-Copy FFI Boundary:** Kotlin never reads file bytes. `ParcelFileDescriptor.detachFd()` hands ownership of the OS file descriptor directly to Rust, eliminating JVM heap copies and JNI buffer marshalling.
- **Zero GC Stalls Under Heavy Transfers:** A dedicated 4-worker `tokio` runtime with bounded backpressure queues and buffer reuse sustains wire-speed 5 GHz transfers without ART garbage-collection hiccups.
- **Hardware-Accelerated Cryptography (`aws-lc-rs` + `blake3`):** Native ARMv8 crypto extensions drive `AES-256-GCM` chunk encryption, `X25519` ECDH, `HKDF-SHA256` per-stream key derivation, constant-time PIN proofs, and SIMD-accelerated `BLAKE3` verification.
- **OS-Level P2P Socket Control (`socket2`):** Rust binds client sockets directly to the Wi-Fi Direct network interface (`SO_BINDTODEVICE` + local P2P IPv4), preventing Android cellular data or home Wi-Fi from hijacking `192.168.49.x` routes.
- **Memory Safety & Small Footprint:** Strict Rust ownership eliminates buffer-handling bugs in untrusted network framing, compiled with `opt-level = 3`, `lto = "thin"`, `codegen-units = 1`, and `strip = "symbols"` into a compact ~7.2 MB R8-minified APK.

| Capability | Typical JVM / Cloud Sharing Apps | ZincDrop (Kotlin + Native Rust) |
| :--- | :--- | :--- |
| **Data Plane** | Managed JVM heap copies across HTTP/WebSocket | **Zero-copy `detachFd()` directly into Rust (`tokio` + `socket2`)** |
| **Pause & Backpressure** | Vulnerable to GC pauses on large files | **Deterministic bounded queues and reusable chunk buffers in Rust** |
| **Network Requirement** | Shared router, hotspot, or internet relay | **Direct Wi-Fi Direct link (5 GHz with Auto fallback, zero internet)** |
| **Key Exchange & Cipher** | Cleartext LAN HTTP or static TLS | **QR 256-bit key or Ephemeral X25519 ECDH + AES-256-GCM** |
| **Verification & Resume** | Post-hoc size check or restart from zero | **Streaming BLAKE3 verification + manifest-scoped chunk resume** |
| **Security PIN** | Rarely supported | **Optional 4 to 6 digit constant-time BLAKE3 PIN challenge** |
| **App Footprint** | 25 to 90+ MB | **~7.2 MB R8-minified APK (`3.1 MB` native `libzincdrop_core.so`)** |

---

## Features

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>Native Rust Multi-Stream Engine</h3>
      Built around <code>tokio</code>, <code>socket2</code>, <code>aws-lc-rs</code>, <code>blake3</code>, and <code>uniffi</code>. Supports 1 to 4 parallel TCP streams, 1 to 4 MB chunks, small-file packing (under <code>256 KiB</code>), and clean cancellation via shared atomic signals.
    </td>
    <td width="50%" valign="top">
      <h3>Nearby Search or QR Pairing</h3>
      Tap <b>Receive</b> to go live silently on the animated Wi-Fi radar. Senders can discover receivers by custom <b>Device Name</b> over Wi-Fi Direct DNS-SD (<code>_zincdrop._tcp</code>) with no QR scan, or scan the 5 GHz QR code in one tap.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>Optional PIN &amp; Consent Gate</h3>
      Enable a 4 to 6 digit <b>Security PIN</b> in Settings, verified in Rust using constant-time BLAKE3 challenge-response before any transfer prompt appears. Zero bytes touch disk until the receiver explicitly taps Accept.
    </td>
    <td width="50%" valign="top">
      <h3>Persistent Receive &amp; Resume</h3>
      One persistent Rust <code>ReceiveSession</code> stays online across unlimited back-to-back transfers. Interrupted transfers resume cleanly from persisted BLAKE3-verified chunk manifests.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>OLED Monochrome Apple-Style UI</h3>
      Opens with a deep-space warp splash screen with synced haptics, flowing into a pure OLED black Compose interface with live searching radar, ambient starfield, History with 1-tap open, and custom SAF Save Location.
    </td>
    <td width="50%" valign="top">
      <h3>Zero-Token In-App Updates</h3>
      CI signs every release with a permanent keystore and publishes SHA-256 checksums plus <code>version.json</code>. Check, verify, and install updates right inside <b>Settings &gt; Software Update</b> without losing app data.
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
        TCP["1 to 4 Parallel TCP Streams<br/>Packed Small Files · 1 to 4 MB Encrypted Chunks"]
    end

    subgraph Receiver["Receiver Device"]
        RRUST["Rust ReceiveSession<br/>Persistent Listener · PIN Verify · Consent · Resume"]
        RFD["POSIX Staging + BLAKE3 Verify"]
        RUI["MediaStore Downloads/ZincDrop<br/>or Custom SAF Folder + History"]
        RRUST --> RFD --> RUI
    end

    SRUST <--> TCP <--> RRUST
```

### Rust Core Stack (`rust/Cargo.toml`)

| Crate | Version | Role in `zincdrop_core` |
| :--- | :--- | :--- |
| **`tokio`** | `1.55.1` | 4-worker multi-threaded async runtime powering concurrent TCP streams and timers |
| **`socket2`** | `0.6.1` | Low-level socket tuning, keepalives, and `SO_BINDTODEVICE` P2P interface binding |
| **`aws-lc-rs`** | `1.20.0` | Ephemeral X25519 ECDH, HKDF-SHA256 key schedule, AES-256-GCM AEAD, constant-time compare |
| **`blake3`** | `1.8.9` | Streaming file integrity digests and cryptographic PIN challenge proofs |
| **`uniffi`** | `0.33.0` | Strongly typed Rust-to-Kotlin FFI objects, callbacks, and error mapping |

| Layer | Responsibility | Stack |
| :--- | :--- | :--- |
| **Android Shell** | Monochrome starfield UI, splash haptics, permissions, Wi-Fi Direct DNS-SD &amp; QR pairing, foreground service, OTA updater | Kotlin, Jetpack Compose, Material 3, CameraX, ZXing |
| **FFI Bridge** | Typed UniFFI records and callbacks (`ReceiveSession`, `TransferListener`, `PinInputProvider`, `ReceiveConsentProvider`) | UniFFI (`0.33.0`) + JNA |
| **Transfer Engine** | Async sockets, P2P interface binding, X25519 ECDH, HKDF-SHA256, AES-256-GCM, BLAKE3, bounded queues, resume store | Rust (`arm64-v8a`, `opt-level = 3`, `lto = "thin"`) |

---

## Security Model

- **Dual key establishment:** QR pairing exchanges a 256-bit random session key optically; QR-less nearby pairing negotiates a fresh forward-secret **X25519** ephemeral session key via **HKDF-SHA256** inside Rust.
- **Per-stream, per-direction keys:** Each stream derives isolated sending and receiving keys with strictly monotonic 96-bit nonces under **AES-256-GCM** (zero nonce reuse).
- **Zero-cleartext PIN verification:** When enabled, the receiver's 4 to 6 digit PIN is proved over the encrypted channel using a 16-byte random challenge and constant-time **BLAKE3** verification (`verify_slices_are_equal`).
- **End-to-end integrity:** Streaming **BLAKE3** checksums verify every received file in Rust before publishing from staging storage.
- **Untrusted metadata protection:** Path traversal (`..`), absolute paths, backslashes, control characters, and drive prefixes are rejected in `rust/src/protocol.rs`; free disk space is validated upfront; and no bytes are written without explicit user acceptance.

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
│   ├── dependabot.yml                # Weekly grouped updates (cargo, gradle, github-actions)
│   └── workflows/
│       ├── quality.yml               # Rust fmt, strict clippy (-D warnings), unit tests, Gradle wrapper check
│       └── build-apk.yml             # Rust cross-build, signed R8 APK, GitHub Release + version.json
├── assets/
│   ├── banner.svg                    # Repository hero artwork
│   └── logo.svg                      # Monochrome geometric brand mark
├── app/                              # Android shell (Kotlin, Jetpack Compose, Material 3)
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
│       └── ui/                       # Minimal starfield, animated Wi-Fi radar, scanner, Settings
├── rust/                             # Native Rust transfer & crypto engine (zincdrop_core)
│   └── src/
│       ├── lib.rs                    # Tokio runtime, UniFFI exports, EngineInfo, cancellation signals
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
1. Enforces `cargo fmt --check`, `cargo clippy --lib -- -D warnings`, and all Rust unit tests.
2. Rebuilds the `arm64-v8a` Rust native engine (`libzincdrop_core.so`) via `cargo-ndk`.
3. Assigns monotonically increasing `versionCode` and `versionName` (`v0.1.<run_number>`, or tag semver on `v*` tags).
4. Signs the R8-minified APK using the permanent CI release keystore so in-app updates preserve app data across upgrades.
5. Publishes the APK, `SHA256SUMS.txt`, and `version.json` to [GitHub Releases](https://github.com/Shubham-Mohite7/zincdrop/releases).

---

<div align="center">

### Community & License

Released under the **MIT License**.

<p>
  <a href="CONTRIBUTING.md">Contributing</a> ·
  <a href="CODE_OF_CONDUCT.md">Code of Conduct</a> ·
  <a href="CHANGELOG.md">Changelog</a> ·
  <a href="SUPPORT.md">Support</a> ·
  <a href="SECURITY.md">Security</a> ·
  <a href="LICENSE">MIT License</a>
</p>

<sub>Built with a native Rust transfer engine and Jetpack Compose.</sub>

</div>
