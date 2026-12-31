# Contributing to ZincDrop

Thank you for your interest in contributing to ZincDrop. We welcome bug fixes, performance improvements, device compatibility fixes, and documentation updates.

## Prerequisites

Make sure your environment has:

- **JDK 17**
- **Android SDK** (`compileSdk 37.1`, `build-tools 37.0.0`, `ndk 29.0.14206865`, `cmake 3.31.6`)
- **Rust stable** with the `aarch64-linux-android` target (`rustup target add aarch64-linux-android`)
- **cargo-ndk** (`cargo install cargo-ndk --locked`)

## Getting Started

1. Fork the repository on GitHub and clone your fork locally.
2. Create a feature or fix branch from `main`:
   ```bash
   git checkout -b fix/your-topic
   ```
3. Make focused, well-tested changes.

## Architectural Rules

Please preserve these core invariants in all pull requests:

1. **Zero-copy FFI boundary:** File bytes must stay inside the Rust engine via `ParcelFileDescriptor.detachFd()`. Never read or pass file payloads across Kotlin and Rust.
2. **Always encrypted & verified:** Keep AES-256-GCM chunk encryption, HKDF-SHA256 per-stream keys, monotonic nonces, and BLAKE3 verification active.
3. **Untrusted metadata:** Sanitize all incoming filenames and paths against traversal (`..`), absolute paths, control characters, and drive prefixes, and validate free space before consent.
4. **Explicit receiver consent:** Never write incoming file bytes to storage before the receiver accepts the transfer.
5. **Versioned permissions:** Handle `NEARBY_WIFI_DEVICES`, `ACCESS_LOCAL_NETWORK` (Android 17+), `ACCESS_FINE_LOCATION` (Android 12 and older), `CAMERA`, and `POST_NOTIFICATIONS` gracefully with clear rationale and denial recovery.

## Local Verification Checklist

Run these checks before opening a pull request:

```bash
# 1. Rust formatting, strict Clippy lints, and unit tests
cd rust
cargo fmt --check
cargo clippy --lib -- -D warnings
cargo test --lib
cd ..

# 2. Rebuild arm64-v8a native library and UniFFI Kotlin bindings (when Rust changes)
./scripts/build-rust.sh

# 3. Build R8-minified release APK
./gradlew assembleRelease --no-daemon
```

## Pull Request Process

- Keep pull requests focused on a single bug fix or feature.
- Do not commit generated binaries inside `app/src/main/jniLibs/` or `app/src/main/java/uniffi/` (CI rebuilds them cleanly from Rust).
- Include test results and affected Android devices/API levels in your PR description.

## Reporting Bugs or Suggesting Features

Use the structured forms under [Issues](https://github.com/Shubham-Mohite7/zincdrop/issues). For security vulnerabilities, see [SECURITY.md](SECURITY.md).
