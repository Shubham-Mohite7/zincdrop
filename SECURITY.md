# Security Policy

The **ZincDrop** project takes cryptographic correctness, safe file handling, and user privacy seriously. Because ZincDrop transfers files directly between Android devices without intermediaries, vulnerabilities in transport framing, key exchange, or path validation directly impact user safety.

## Supported Versions

Security fixes are released on the `main` branch and published as signed APK builds on [GitHub Releases](https://github.com/Shubham-Mohite7/zincdrop/releases).

| Version | Supported | Notes |
| :--- | :--- | :--- |
| Latest release on `main` | Yes | Actively maintained; users can update directly via **Settings -> Software Update**. |
| Older releases | No | Please update to the latest release build before reporting issues. |

## Reporting a Vulnerability

> [!CAUTION]
> Please **do not** report security vulnerabilities through public GitHub issues, pull requests, or discussions.

If you discover a vulnerability in ZincDrop (for example in protocol framing, key agreement, nonce management, PIN challenge-response, Wi-Fi Direct pairing, or file/path sanitization), report it privately using one of the following channels:

1. **GitHub Security Advisories (Preferred):** Submit a private report via the repository's **Security -> Advisories -> Report a vulnerability** page.
2. **Direct Maintainer Email:** Contact **Shubham Mohite** at [mohite.exe@gmail.com](mailto:mohite.exe@gmail.com) with `[ZincDrop Security]` in the subject line.

### What to Include in Your Report

- A clear description of the vulnerability and its potential security impact.
- Step-by-step reproduction instructions or a minimal proof of concept.
- The affected component or file path (for example `rust/src/` or `app/src/main/java/com/example/zincdrop/`).
- Device model(s) and Android API level(s), if device-specific.

### Disclosure & Response Timeline

- **Acknowledgment:** Within 48 hours of receiving your report.
- **Triage & Assessment:** Initial technical assessment and severity confirmation within 5 business days.
- **Remediation & Coordinated Disclosure:** A fix is developed, verified in CI, and published as a signed release before any public advisory is disclosed.

## Security Architecture Summary

| Layer | Design & Controls |
| :--- | :--- |
| **Key Agreement** | QR pairing shares an ephemeral 256-bit random session key optically. QR-less nearby pairing performs an ephemeral **X25519 ECDH** exchange with **HKDF-SHA256** key derivation via `aws-lc-rs`. |
| **Stream & Nonce Isolation** | Independent **AES-256-GCM** keys are derived per session, TCP stream ID, and direction, paired with strictly monotonic 96-bit nonces to prevent nonce reuse. |
| **Integrity & Resume** | Transfers are verified with **BLAKE3** (`blake3` crate), with persisted chunk state for safe resumable transfers. |
| **PIN Protection** | Optional 4 to 6 digit receiver PINs use constant-time **BLAKE3** challenge-response verification so the raw PIN is never transmitted over the network. |
| **Untrusted Input & Consent** | Received filenames and paths are sanitized against traversal (`..`), absolute paths, control characters, and drive prefixes; free storage is checked upfront; and zero file bytes are written until explicit user acceptance. |
| **Zero-Copy Boundary** | File descriptors (`detachFd()`) keep raw file I/O isolated in the Rust engine rather than buffering payloads across the Kotlin/JVM heap. |

## Repository Security Practices

- GitHub **Secret Scanning** and **Push Protection** are enabled on the repository.
- Automated dependency monitoring and vulnerability updates are configured via Dependabot.
- Release APKs are built deterministically in GitHub Actions with SHA-256 verification metadata.

## Scope Exclusions

The following scenarios are generally outside the threat model unless a specific ZincDrop implementation bug is demonstrated:

- Compromised, rooted, or physically unlocked devices where an attacker already has OS-level permissions or local file access.
- Vulnerabilities exclusively within the underlying Android OS Wi-Fi Direct driver or hardware firmware.
