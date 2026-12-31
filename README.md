<p align="left">
  <img src="assets/logo.svg" alt="ZincDrop Logo" width="84" height="84" />
</p>

# ZincDrop

**Fast, encrypted, peer-to-peer Android file sharing.**  
Send files directly between two Android phones with no router, no internet, no account, and no server.

![Platform](https://img.shields.io/badge/Platform-Android%2010%2B%20(API%2029--37)-111113?style=flat-square)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a-0071E3?style=flat-square)
![Engine](https://img.shields.io/badge/Engine-Rust%20%2B%20UniFFI-28CD41?style=flat-square)
![APK](https://img.shields.io/badge/Release%20APK-4.8%20MB-5E5CE6?style=flat-square)
![License](https://img.shields.io/badge/License-Proprietary-FF3B30?style=flat-square)

---

## Overview

ZincDrop pairs two Android devices over a direct **5 GHz Wi-Fi Direct** link using a single QR code scan, then transfers files over a multi-stream TCP engine written in Rust. All file bytes stay out of the JVM: Kotlin opens Android Storage Access Framework (SAF) file descriptors and hands them to Rust with `detachFd()`.

## Key Highlights

- **Instant QR Pairing:** Receiver hosts a random `DIRECT-ZD-...` 5 GHz Wi-Fi Direct group (with automatic band fallback) and displays a QR code containing the network name, passphrase, session key, port, and protocol version.
- **Native Rust Transfer Engine (`1.3 MB` `.so`):** Built with `tokio`, `socket2`, `aws-lc-rs`, `blake3`, and `uniffi` for `arm64-v8a`.
- **Zero-Copy Boundary:** File bytes never cross the Kotlin/Rust boundary (`ParcelFileDescriptor.detachFd()`).
- **End-to-End Encryption:** Every chunk is encrypted and authenticated with **AES-256-GCM** using **HKDF-SHA256** keys derived per session, stream, and direction, with strictly monotonic 96-bit nonces.
- **Integrity and Resume:** Streaming **BLAKE3** verification on every file, persistent chunk-level resume state, and automatic packing for small files under `256 KiB`.
- **Receiver Safety:** Path traversal protection, free-space validation, and explicit receiver acceptance before any file bytes are written.
- **Lightweight Build:** Ships as a **4.8 MB** R8-minified, resource-shrunk release APK (down from 81 MB debug).
- **Modern UI:** Minimal, Apple-inspired Jetpack Compose Material 3 interface with an animated radar pulse, throughput ring gauge, spring-sliding segmented controls, haptic feedback, and a frosted floating dock.

## Architecture

| Layer | Responsibility | Stack |
| --- | --- | --- |
| Android Shell | UI, permissions, Wi-Fi Direct, QR generation/scanning, SAF file descriptors, foreground service | Kotlin, Jetpack Compose, Material 3, CameraX, ZXing |
| FFI Bridge | Typed bindings with zero file-byte copying (`detachFd()`) | UniFFI (`0.33.0`) + JNA |
| Transfer Engine | Multi-stream TCP (1 to 4 streams, 1 to 4 MB chunks), bounded disk/network queues, encryption, hashing, resume | Rust, `tokio`, `socket2`, `aws-lc-rs`, `blake3` |

## Permissions

ZincDrop requests only the permissions required by each Android version, with in-app rationale and graceful denial handling:

- **Android 13+ (API 33+):** `NEARBY_WIFI_DEVICES` (`neverForLocation`)
- **Android 17+ (API 37+):** `ACCESS_LOCAL_NETWORK` for direct local Wi-Fi Direct TCP sockets
- **Android 12 and older (API 29 to 32):** `ACCESS_FINE_LOCATION` (required by the OS for Wi-Fi Direct; never stored or transmitted)
- **QR Pairing:** `CAMERA`
- **Background Transfers:** `POST_NOTIFICATIONS` and `FOREGROUND_SERVICE_DATA_SYNC`

## Repository Structure

```text
zincdrop/
├── .github/workflows/build-apk.yml   # Automated test, native build, R8 APK, and GitHub Releases
├── app/                              # Android app (Kotlin, Jetpack Compose, Material 3)
│   └── src/main/java/com/example/zincdrop/
│       ├── engine/                   # UniFFI bridge, tuning sweep, one-to-many, folder sync
│       ├── model/                    # QR pairing payload encoder/decoder
│       ├── p2p/                      # Wi-Fi Direct 5 GHz controller with Auto fallback
│       ├── permissions/              # Version-aware permission specs and checks
│       ├── qr/                       # ZXing QR bitmap generator
│       ├── service/                  # dataSync foreground transfer service
│       └── ui/                       # Apple-inspired Compose UI, animations, lean vector icons
├── rust/                             # Native Rust transfer engine crate (zincdrop_core)
│   └── src/
│       ├── crypto.rs                 # HKDF-SHA256 + AES-256-GCM + monotonic nonces
│       ├── protocol.rs               # Framing, sanitization, free-space check, small-file packing
│       ├── resume.rs                 # Persistent chunk-level resume store
│       ├── socket.rs                 # Tuned TCP sockets (socket2)
│       ├── speed_test.rs             # Multi-stream memory-to-memory benchmark
│       └── transfer.rs               # FD-based transfer engine with bounded queues and BLAKE3
└── scripts/build-rust.sh             # Cross-compiles arm64-v8a .so and generates UniFFI Kotlin bindings
```

## Development and Building

### Prerequisites
- JDK 17
- Android SDK (`compileSdk 37.1`, `build-tools 37.0.0`, `ndk 29.0.14206865`, `cmake 3.31.6`)
- Rust stable toolchain with `aarch64-linux-android` target and `cargo-ndk`

### Run Checks and Build Locally
```bash
# 1. Verify Rust formatting, lints, and unit tests
cd rust
cargo fmt --check
cargo clippy --lib -- -D warnings
cargo test --lib
cd ..

# 2. Build arm64-v8a native library and Kotlin UniFFI bindings
./scripts/build-rust.sh

# 3. Build R8-minified release APK (4.8 MB) or debug APK
./gradlew assembleRelease
# or
./gradlew assembleDebug
```

## Automated Releases and Signing

Every push to `main` builds and tests the Rust engine, runs `./gradlew assembleRelease`, generates `SHA256SUMS.txt`, and publishes a GitHub prerelease (`v<versionName>-build.<run_number>`). Pushing a semantic version tag (for example `v0.2.0`) publishes a full release.

To sign release APKs with your own keystore instead of the default debug key fallback, configure these repository secrets in **Settings > Secrets and variables > Actions**:

- `KEYSTORE_BASE64`: base64-encoded `.jks` file
- `ZINCDROP_KEYSTORE_PASSWORD`
- `ZINCDROP_KEY_ALIAS`
- `ZINCDROP_KEY_PASSWORD`

## Roadmap Status

- **Phase 1:** Wi-Fi Direct 5 GHz pairing, QR code flow, and memory-to-memory speed test (MB/s)
- **Phase 2:** Single and multiple file transfer with foreground service notifications
- **Phase 3:** AES-256-GCM encryption, BLAKE3 verification, and chunk-level resume persistence
- **Phase 4:** 1/2/4 stream tuning sweep, one-to-many sending, and folder sync (`OpenDocumentTree`)

## License

Copyright (c) 2026 Shubham Mohite. All Rights Reserved.  
This repository is **proprietary and not open source**. See [LICENSE](LICENSE) for full terms.
