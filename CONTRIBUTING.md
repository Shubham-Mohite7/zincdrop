# Contributing to ZincDrop

Thank you for your interest in contributing to **ZincDrop**. We welcome bug fixes, device compatibility improvements, Rust transfer-engine optimizations, UI/UX refinements, test coverage, and documentation updates.

> [!IMPORTANT]
> If you have discovered a security or cryptographic issue, please do **not** open a public issue or pull request. Follow the private disclosure instructions in [SECURITY.md](SECURITY.md).

## Ways to Contribute

- **Bug Fixes & OEM Compatibility:** Report or fix Wi-Fi Direct group creation, service discovery, or Android permission edge cases across different devices and Android versions (`minSdk 29` through `targetSdk 37`).
- **Rust Transfer Engine:** Improve throughput, memory reuse, error handling, or unit test coverage in `rust/src/`.
- **Compose UI & Accessibility:** Refine monochrome Jetpack Compose components, animations, or ergonomics in `app/src/main/java/com/example/zincdrop/ui/`.
- **Documentation & Tests:** Improve guides, inline comments, or automated Kotlin/Rust test coverage.

## Development Environment

Make sure your local environment matches the toolchain pinned in CI:

| Component | Version / Requirement |
| :--- | :--- |
| **JDK** | 17 (Temurin recommended) |
| **Android SDK** | `compileSdk 37.1`, `build-tools 37.0.0` |
| **Android NDK / CMake** | `ndk 29.0.14206865`, `cmake 3.31.6` |
| **Rust** | `stable` with `rustfmt`, `clippy`, and target `aarch64-linux-android` |
| **cargo-ndk** | `cargo install cargo-ndk --locked` |

## Getting Started

1. Fork `Shubham-Mohite7/zincdrop` on GitHub and clone your fork:
   ```bash
   git clone https://github.com/<your-username>/zincdrop.git
   cd zincdrop
   ```
2. Add the upstream remote so you can stay in sync with `main`:
   ```bash
   git remote add upstream https://github.com/Shubham-Mohite7/zincdrop.git
   ```
3. Create a descriptive branch from `main` using a conventional prefix (`feat/`, `fix/`, `perf/`, `docs/`, `chore/`):
   ```bash
   git checkout -b fix/your-topic
   ```

## Project Layout

```text
zincdrop/
├── app/                         # Android Kotlin + Jetpack Compose application (UI, Wi-Fi Direct, SAF, Service)
│   └── src/main/java/com/example/zincdrop/
├── rust/                        # Native Rust transfer engine (tokio, socket2, aws-lc-rs, blake3, uniffi)
│   └── src/
├── scripts/build-rust.sh        # Builds arm64-v8a libzincdrop_core.so and regenerates UniFFI Kotlin bindings
├── gradle/libs.versions.toml    # Centralized Android/Kotlin dependency catalog
└── .github/workflows/           # CI quality checks (quality.yml) and release APK builds (build-apk.yml)
```

## Architectural & Security Invariants

Every pull request must preserve ZincDrop's core design guarantees:

1. **Zero-Copy FFI Boundary:** File bytes must stay inside the Rust engine via `ParcelFileDescriptor.detachFd()`. Never stream or copy file payloads across the Kotlin/Rust FFI boundary.
2. **Always Encrypted & Integrity-Verified:** Keep `AES-256-GCM` chunk encryption, `HKDF-SHA256` per-session/per-stream key derivation, strictly monotonic 96-bit nonces, and `BLAKE3` verification active for all transfers.
3. **Treat All Metadata as Untrusted:** Sanitize every incoming filename and relative path against path traversal (`..`), absolute paths, control characters, and drive prefixes, and validate available storage before user consent.
4. **Explicit Receiver Consent:** Never write incoming file bytes to user storage before the receiver explicitly accepts the transfer.
5. **API-Level Permissions:** Handle `NEARBY_WIFI_DEVICES` (Android 13+), `ACCESS_LOCAL_NETWORK` (Android 17+), `ACCESS_FINE_LOCATION` (Android 12 and older), `CAMERA`, and `POST_NOTIFICATIONS` with clear user rationale and graceful denial recovery.
6. **Code Style:** Follow `.editorconfig` formatting conventions (4-space indentation, LF line endings, trailing newline).

## Pre-PR Verification Checklist

Run these checks locally before opening a pull request. The same Rust and Gradle wrapper checks are enforced automatically by CI (`Code Quality` and `Build ZincDrop APK`):

```bash
# 1. Rust formatting, strict Clippy lints, and unit tests
cd rust
cargo fmt --check
cargo clippy --lib -- -D warnings
cargo test --lib -- --nocapture
cd ..

# 2. Rebuild arm64-v8a native library and UniFFI Kotlin bindings (if Rust code changed)
./scripts/build-rust.sh

# 3. Verify Android Kotlin compilation
./gradlew compileDebugKotlin --no-daemon
```

## Pull Request Process

- Keep pull requests focused on a single fix, improvement, or feature.
- Use clear commit and PR titles following Conventional Commits (for example, `fix(p2p): handle 5 GHz group fallback timeout` or `perf(rust): reuse aligned chunk buffers`).
- Do **not** manually edit generated files under `app/src/main/java/uniffi/` or commit unverified prebuilt `.so` binaries; run `./scripts/build-rust.sh` only when intentionally updating Rust bindings, as CI also rebuilds `zincdrop_core` cleanly from `rust/`.
- Describe the problem, your solution, local verification results, and the Android devices / API levels tested in the PR description.
- All pull requests to `main` require passing CI checks (`Rust Format, Clippy & Unit Tests`, `Gradle Wrapper & Hygiene Checks`, `Build Rust Engine & Android APK`), resolved review conversations, and maintainer review.

## Community & Support

- **Code of Conduct:** All contributors are expected to uphold [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md).
- **Bug Reports & Feature Requests:** Open a structured issue via [GitHub Issues](https://github.com/Shubham-Mohite7/zincdrop/issues).
- **General Support:** See [SUPPORT.md](SUPPORT.md).
