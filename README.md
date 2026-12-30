# ZincDrop

Fast, direct Android-to-Android file sharing with no router, internet, account, or server.

- **Android shell:** Kotlin, Jetpack Compose, Material 3 (`minSdk 29`, `targetSdk 37`)
- **Transfer engine:** Rust (`tokio`, `socket2`, `aws-lc-rs`, `blake3`, `uniffi`) built with `cargo-ndk` for `arm64-v8a`
- **Transport:** Wi-Fi Direct (5 GHz preferred with automatic band fallback), QR-code pairing, multi-stream TCP

## Phases

1. Wi-Fi Direct pairing plus memory-to-memory speed test (MB/s)
2. Single and multiple file transfer with a foreground service
3. AES-256-GCM encryption, BLAKE3 verification, and chunk-level resume
4. Stream tuning (1, 2, 4 streams), one-to-many sending, and folder sync
