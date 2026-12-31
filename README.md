<div align="center">

<img src="assets/logo.svg" alt="ZincDrop" width="96" height="96" />

# ZincDrop

**Direct. Encrypted. Blazing fast.**  
Peer-to-peer Android file sharing with no router, no internet, no account, and no server.

<p>
  <img src="https://img.shields.io/badge/Android-10%2B%20(API%2029--37)-0E0E14?style=for-the-badge&logo=android&logoColor=30D158" alt="Android 10+" />
  <img src="https://img.shields.io/badge/Rust-arm64--v8a%20(1.3%20MB)-0E0E14?style=for-the-badge&logo=rust&logoColor=5AD2FF" alt="Rust arm64-v8a" />
  <img src="https://img.shields.io/badge/APK-4.8%20MB-0E0E14?style=for-the-badge&color=B18CFF" alt="4.8 MB APK" />
  <img src="https://img.shields.io/badge/Encryption-AES--256--GCM-0E0E14?style=for-the-badge&color=5AD2FF" alt="AES-256-GCM" />
  <img src="https://img.shields.io/badge/License-Ask%20First-0E0E14?style=for-the-badge&color=FF453A" alt="Ask First License" />
</p>

<p>
  <a href="#highlights">Highlights</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="#security-model">Security</a> ·
  <a href="#permissions">Permissions</a> ·
  <a href="#build-locally">Build</a> ·
  <a href="#releases">Releases</a>
</p>

</div>

---

## Highlights

<table>
  <tr>
    <td width="50%" valign="top">
      <h3>Instant QR Pairing</h3>
      Receiver creates a random <code>DIRECT-ZD-...</code> 5 GHz Wi-Fi Direct group (with automatic band fallback). Sender scans one QR code and connects immediately.
    </td>
    <td width="50%" valign="top">
      <h3>Native Rust Engine</h3>
      Built with <code>tokio</code>, <code>socket2</code>, <code>aws-lc-rs</code>, <code>blake3</code>, and <code>uniffi</code>. Ships as a stripped <b>1.3 MB</b> <code>arm64-v8a</code> library.
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>Zero-Copy Boundary</h3>
      Kotlin opens Android SAF file descriptors and hands them straight to Rust via <code>detachFd()</code>. File bytes never cross the Kotlin/Rust boundary.
    </td>
    <td width="50%" valign="top">
      <h3>Tiny 4.8 MB APK</h3>
      Lightweight SF-style vector icons, R8 minification, and resource shrinking cut the release APK by <b>94%</b> (from 81 MB down to <b>4.8 MB</b>).
    </td>
  </tr>
  <tr>
    <td width="50%" valign="top">
      <h3>Built to Finish</h3>
      1 to 4 parallel TCP streams, 1 to 4 MB chunks, bounded disk/network queues, small-file packing under <code>256 KiB</code>, and persistent chunk-level resume.
    </td>
    <td width="50%" valign="top">
      <h3>Cosmic Glass UI</h3>
      Launches with a deep-space galaxy splash screen, warp stars, neon cyan/violet ribbons, and synced haptics, flowing into a matching obsidian glass Compose UI.
    </td>
  </tr>
</table>

---

## Architecture

```mermaid
flowchart LR
    subgraph Sender["Sender Device"]
        SUI["Kotlin + Compose UI<br/>QR Scanner · SAF Picker"]
        SFD["detachFd()"]
        SRUST["Rust Engine<br/>tokio · AES-256-GCM · BLAKE3"]
        SUI --> SFD --> SRUST
    end

    subgraph Link["Direct 5 GHz Wi-Fi Direct"]
        TCP["1 to 4 Parallel TCP Streams<br/>1 to 4 MB Encrypted Chunks"]
    end

    subgraph Receiver["Receiver Device"]
        RRUST["Rust Engine<br/>Consent · Verify · Resume"]
        RFD["MediaStore FD"]
        RUI["Kotlin + Compose UI<br/>QR Host · Foreground Service"]
        RRUST --> RFD --> RUI
    end

    SRUST <--> TCP <--> RRUST
```

| Layer | Responsibility | Stack |
| :--- | :--- | :--- |
| **Android Shell** | UI, splash haptics, permissions, Wi-Fi Direct, QR pairing, foreground service | Kotlin, Jetpack Compose, Material 3, CameraX, ZXing |
| **FFI Bridge** | Strongly typed boundary with zero file-byte copying | UniFFI (`0.33.0`) + JNA |
| **Transfer Engine** | Multi-stream TCP, chunking, encryption, BLAKE3 verification, resume | Rust, `tokio`, `socket2`, `aws-lc-rs`, `blake3` |

---

## Security Model

- **Per-stream keys:** Derived via **HKDF-SHA256** from the QR session key, bound to stream ID and direction.
- **Authenticated encryption:** Every chunk is sealed with **AES-256-GCM** using strictly monotonic 96-bit nonces (zero nonce reuse).
- **End-to-end verification:** Every file is hashed with **BLAKE3** on send and verified on receive before completion.
- **Untrusted metadata protection:** Incoming names and relative paths are sanitized to block path traversal (`..`), absolute paths, control characters, and drive prefixes.
- **Consent first:** Free space is validated upfront, and the receiver must explicitly accept every incoming transfer before any file bytes are written.

---

## Permissions

Only the permissions required for each Android version are requested, with clear in-app rationale and graceful denial handling:

| Android Version | Permission | Purpose |
| :--- | :--- | :--- |
| **Android 13+ (API 33+)** | `NEARBY_WIFI_DEVICES` | Direct Wi-Fi Direct pairing (`neverForLocation`) |
| **Android 17+ (API 37+)** | `ACCESS_LOCAL_NETWORK` | Direct TCP sockets over Wi-Fi Direct |
| **Android 12 and older** | `ACCESS_FINE_LOCATION` | OS requirement for Wi-Fi Direct (never stored or sent) |
| **All versions** | `CAMERA` | One-scan QR code pairing |
| **All versions** | `POST_NOTIFICATIONS` / `FOREGROUND_SERVICE_DATA_SYNC` | Live speed, progress, and background transfers |
| **All versions** | `VIBRATE` | Synced splash choreography and UI haptics |

---

## Project Layout

```text
zincdrop/
├── .github/workflows/build-apk.yml   # Tests, native build, R8 APK, and GitHub Releases
├── assets/logo.svg                   # Clean vector brand mark
├── app/                              # Android app (Kotlin, Jetpack Compose, Material 3)
│   └── src/main/java/com/example/zincdrop/
│       ├── SplashActivity.kt         # Galaxy warp splash screen + synced haptics
│       ├── engine/                   # UniFFI bridge, stream tuning, multi-peer, folder sync
│       ├── model/                    # QR pairing payload codec
│       ├── p2p/                      # Wi-Fi Direct 5 GHz controller + Auto fallback
│       ├── permissions/              # Version-aware permission helper
│       ├── qr/                       # ZXing QR generator
│       ├── service/                  # Foreground dataSync transfer service
│       └── ui/                       # Obsidian neon-glass UI, starfield, radar, gauge, icons
├── rust/                             # Native Rust engine (zincdrop_core)
│   └── src/
│       ├── crypto.rs                 # HKDF-SHA256 + AES-256-GCM + monotonic nonces
│       ├── protocol.rs               # Framing, path sanitization, small-file packing
│       ├── resume.rs                 # Persistent chunk-level resume store
│       ├── socket.rs                 # Tuned TCP sockets (socket2)
│       ├── speed_test.rs             # Multi-stream memory-to-memory speed test
│       └── transfer.rs               # FD-based transfer engine with bounded queues
└── scripts/build-rust.sh             # Cross-compiles arm64-v8a .so and generates UniFFI Kotlin
```

---

## Build Locally

**Requirements:** JDK 17 · Android SDK (`compileSdk 37.1`, `build-tools 37.0.0`, `ndk 29.0.14206865`, `cmake 3.31.6`) · Rust stable (`aarch64-linux-android`) · `cargo-ndk`

```bash
# 1. Verify Rust formatting, lints, and unit tests
cd rust
cargo fmt --check && cargo clippy --lib -- -D warnings && cargo test --lib
cd ..

# 2. Cross-compile arm64-v8a engine and generate UniFFI Kotlin bindings
./scripts/build-rust.sh

# 3. Build the 4.8 MB R8-minified release APK
./gradlew assembleRelease
```

---

## Releases

Every merge to `main` runs tests, builds the **4.8 MB** R8-minified `arm64-v8a` APK, generates `SHA256SUMS.txt`, and publishes a GitHub prerelease (`v<versionName>-build.<run_number>`). Pushing a tag (for example `v0.2.0`) publishes a full release.

To sign CI builds with your own keystore, add these secrets under **Settings > Secrets and variables > Actions**:

- `KEYSTORE_BASE64`
- `ZINCDROP_KEYSTORE_PASSWORD`
- `ZINCDROP_KEY_ALIAS`
- `ZINCDROP_KEY_PASSWORD`

---

## Roadmap

- [x] **Phase 1:** Wi-Fi Direct 5 GHz pairing, QR flow, and memory-to-memory speed test (MB/s)
- [x] **Phase 2:** Single and multiple file transfer with foreground service
- [x] **Phase 3:** AES-256-GCM encryption, BLAKE3 verification, and chunk-level resume
- [x] **Phase 4:** 1/2/4 stream tuning sweep, one-to-many sending, and folder sync
- [x] **Polish:** Cosmic splash screen with synced haptics, obsidian neon-glass UI, custom adaptive icon, and 4.8 MB release APK

---

<div align="center">

### License

**Not open source.** You are welcome to look at the code.  
Before using, copying, modifying, sharing, or distributing any part of ZincDrop, please ask first: **Shubham Mohite** (`mohite.exe@gmail.com`).  
See [LICENSE](LICENSE) for details.

<sub>Built with Kotlin, Jetpack Compose, and Rust.</sub>

</div>
