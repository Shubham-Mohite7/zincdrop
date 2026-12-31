# Security Policy

## Reporting a Vulnerability

If you discover a security or cryptographic issue in ZincDrop (protocol framing, key agreement, nonce handling, PIN verification, or path sanitization), please report it privately before opening a public issue:

- Contact: **Shubham Mohite** (`mohite.exe@gmail.com`)
- Please include steps to reproduce, Android API level / device model if applicable, and the affected module (`rust/src/` or `app/src/`).

## Security Architecture Summary

- **Key Agreement:** Direct QR pairing exchanges a 256-bit random session key optically; QR-less nearby pairing uses ephemeral X25519 ECDH with HKDF-SHA256 key derivation (`aws-lc-rs`).
- **Stream & Nonce Isolation:** Separate AES-256-GCM keys are derived per session, TCP stream ID, and traffic direction, paired with strictly monotonic 96-bit nonces.
- **PIN Protection:** Optional 4 to 6 digit receiver PINs use constant-time BLAKE3 challenge-response verification so the raw PIN never travels on the wire.
- **Untrusted Metadata & Consent:** Incoming paths are sanitized against traversal (`..`), absolute paths, control characters, and drive prefixes; free space is checked upfront; and no bytes hit disk before explicit user acceptance.
