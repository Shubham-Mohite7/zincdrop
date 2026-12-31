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

## Building Locally

```bash
./scripts/build-rust.sh
./gradlew assembleDebug
```

## Signed Release APKs (GitHub Actions)

Every push to `main` publishes a prerelease with `SHA256SUMS.txt`, and every `v*` tag publishes a full release. To switch CI from debug APKs to signed release APKs, add these GitHub repository secrets:

- `KEYSTORE_BASE64`: base64-encoded `.jks` keystore (`base64 -i zincdrop-release.jks | pbcopy`)
- `ZINCDROP_KEYSTORE_PASSWORD`
- `ZINCDROP_KEY_ALIAS`
- `ZINCDROP_KEY_PASSWORD`
