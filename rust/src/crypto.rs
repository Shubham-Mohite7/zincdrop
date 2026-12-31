use crate::error::ZincError;
use aws_lc_rs::aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_256_GCM, NONCE_LEN};
use aws_lc_rs::agreement::{agree_ephemeral, EphemeralPrivateKey, UnparsedPublicKey, X25519};
use aws_lc_rs::constant_time::verify_slices_are_equal;
use aws_lc_rs::hkdf::{KeyType, Salt, HKDF_SHA256};
use aws_lc_rs::rand::{SecureRandom, SystemRandom};

pub const SESSION_KEY_LEN: usize = 32;
pub const TAG_LEN: usize = 16;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum Direction {
    SenderToReceiver = 1,
    ReceiverToSender = 2,
}

struct Aes256KeyLen;

impl KeyType for Aes256KeyLen {
    fn len(&self) -> usize {
        SESSION_KEY_LEN
    }
}

/// Generates a cryptographically secure 32-byte session key.
pub fn generate_session_key() -> Result<Vec<u8>, ZincError> {
    let rng = SystemRandom::new();
    let mut key = vec![0u8; SESSION_KEY_LEN];
    rng.fill(&mut key).map_err(|_| ZincError::Crypto {
        reason: "failed to generate random session key".into(),
    })?;
    Ok(key)
}

/// Generates a 16-byte cryptographic challenge for PIN verification.
pub fn random_challenge() -> Result<[u8; 16], ZincError> {
    let rng = SystemRandom::new();
    let mut out = [0u8; 16];
    rng.fill(&mut out).map_err(|_| ZincError::Crypto {
        reason: "failed to generate random challenge".into(),
    })?;
    Ok(out)
}

/// Computes a challenge-bound PIN proof without transmitting the raw PIN.
pub fn compute_pin_proof(session_key: &[u8], challenge: &[u8; 16], pin: &str) -> [u8; 32] {
    let mut hasher = blake3::Hasher::new();
    hasher.update(b"zincdrop-pin-v1");
    hasher.update(session_key);
    hasher.update(challenge);
    hasher.update(pin.as_bytes());
    *hasher.finalize().as_bytes()
}

/// Constant-time verification of a peer's PIN challenge response.
pub fn verify_pin_proof(
    session_key: &[u8],
    challenge: &[u8; 16],
    expected_pin: &str,
    candidate_proof: &[u8],
) -> bool {
    let expected = compute_pin_proof(session_key, challenge, expected_pin);
    verify_slices_are_equal(&expected, candidate_proof).is_ok()
}

/// Ephemeral X25519 keypair used when pairing nearby devices without scanning a QR code.
pub struct EphemeralKeyPair {
    private_key: EphemeralPrivateKey,
    public_bytes: [u8; 32],
}

impl EphemeralKeyPair {
    pub fn generate() -> Result<Self, ZincError> {
        let rng = SystemRandom::new();
        let private_key =
            EphemeralPrivateKey::generate(&X25519, &rng).map_err(|_| ZincError::Crypto {
                reason: "failed to generate X25519 keypair".into(),
            })?;
        let public_key = private_key
            .compute_public_key()
            .map_err(|_| ZincError::Crypto {
                reason: "failed to compute X25519 public key".into(),
            })?;
        let mut public_bytes = [0u8; 32];
        if public_key.as_ref().len() != 32 {
            return Err(ZincError::Crypto {
                reason: "unexpected X25519 public key length".into(),
            });
        }
        public_bytes.copy_from_slice(public_key.as_ref());
        Ok(Self {
            private_key,
            public_bytes,
        })
    }

    pub fn public_bytes(&self) -> &[u8; 32] {
        &self.public_bytes
    }

    pub fn derive_session_key(self, peer_public: &[u8]) -> Result<Vec<u8>, ZincError> {
        if peer_public.len() != 32 {
            return Err(ZincError::Protocol {
                reason: "invalid X25519 peer public key length".into(),
            });
        }
        let peer_key = UnparsedPublicKey::new(&X25519, peer_public);
        agree_ephemeral(
            self.private_key,
            peer_key,
            ZincError::Crypto {
                reason: "X25519 key agreement failed".into(),
            },
            |shared_secret| {
                let salt = Salt::new(HKDF_SHA256, b"zincdrop-x25519-session-v1");
                let prk = salt.extract(shared_secret);
                let info = [b"zincdrop/v1/session-key".as_slice()];
                let okm = prk
                    .expand(&info, Aes256KeyLen)
                    .map_err(|_| ZincError::Crypto {
                        reason: "HKDF session expand failed".into(),
                    })?;
                let mut key = vec![0u8; SESSION_KEY_LEN];
                okm.fill(&mut key).map_err(|_| ZincError::Crypto {
                    reason: "HKDF session fill failed".into(),
                })?;
                Ok(key)
            },
        )
    }
}

/// Derives a unique AES-256-GCM key bound to session, stream ID, and direction.
pub fn derive_stream_key(
    session_key: &[u8],
    stream_id: u8,
    direction: Direction,
) -> Result<[u8; SESSION_KEY_LEN], ZincError> {
    if session_key.len() != SESSION_KEY_LEN {
        return Err(ZincError::InvalidArgument {
            reason: format!("session key must be {SESSION_KEY_LEN} bytes"),
        });
    }

    let salt = Salt::new(HKDF_SHA256, b"zincdrop-v1-salt");
    let prk = salt.extract(session_key);
    let info_str = format!("zincdrop/v1/aes256gcm/s{stream_id}/d{}", direction as u8);
    let info = [info_str.as_bytes()];
    let okm = prk
        .expand(&info, Aes256KeyLen)
        .map_err(|_| ZincError::Crypto {
            reason: "HKDF expand failed".into(),
        })?;

    let mut out = [0u8; SESSION_KEY_LEN];
    okm.fill(&mut out).map_err(|_| ZincError::Crypto {
        reason: "HKDF fill failed".into(),
    })?;
    Ok(out)
}

/// Per-stream, per-direction AEAD cipher with strictly monotonic nonces.
pub struct StreamCipher {
    key: LessSafeKey,
    stream_id: u8,
    direction: Direction,
    counter: u64,
}

impl StreamCipher {
    pub fn new(session_key: &[u8], stream_id: u8, direction: Direction) -> Result<Self, ZincError> {
        let raw = derive_stream_key(session_key, stream_id, direction)?;
        let unbound = UnboundKey::new(&AES_256_GCM, &raw).map_err(|_| ZincError::Crypto {
            reason: "invalid AES-256-GCM key".into(),
        })?;
        Ok(Self {
            key: LessSafeKey::new(unbound),
            stream_id,
            direction,
            counter: 0,
        })
    }

    fn next_nonce(&mut self) -> Result<[u8; NONCE_LEN], ZincError> {
        if self.counter == u64::MAX {
            return Err(ZincError::Crypto {
                reason: "nonce counter exhausted".into(),
            });
        }
        let seq = self.counter;
        self.counter += 1;
        Ok(make_nonce(self.stream_id, self.direction, seq))
    }

    /// Encrypts `buf` in place and appends the 16-byte authentication tag.
    pub fn seal_in_place(&mut self, aad: &[u8], buf: &mut Vec<u8>) -> Result<u64, ZincError> {
        let seq = self.counter;
        let nonce_bytes = self.next_nonce()?;
        let nonce = Nonce::assume_unique_for_key(nonce_bytes);
        self.key
            .seal_in_place_append_tag(nonce, Aad::from(aad), buf)
            .map_err(|_| ZincError::Crypto {
                reason: "AES-256-GCM seal failed".into(),
            })?;
        Ok(seq)
    }

    /// Decrypts `buf` (ciphertext + 16-byte tag) in place using the provided sequence number.
    pub fn open_in_place<'a>(
        &self,
        seq: u64,
        aad: &[u8],
        buf: &'a mut [u8],
    ) -> Result<&'a mut [u8], ZincError> {
        let nonce_bytes = make_nonce(self.stream_id, self.direction, seq);
        let nonce = Nonce::assume_unique_for_key(nonce_bytes);
        self.key
            .open_in_place(nonce, Aad::from(aad), buf)
            .map_err(|_| ZincError::Crypto {
                reason: "AES-256-GCM authentication failed".into(),
            })
    }
}

/// Builds a 96-bit nonce unique per `(stream_id, direction, seq)`.
pub fn make_nonce(stream_id: u8, direction: Direction, seq: u64) -> [u8; NONCE_LEN] {
    let mut nonce = [0u8; NONCE_LEN];
    nonce[0] = 0x5A; // 'Z'
    nonce[1] = 0x44; // 'D'
    nonce[2] = stream_id;
    nonce[3] = direction as u8;
    nonce[4..12].copy_from_slice(&seq.to_be_bytes());
    nonce
}

pub fn build_aad(protocol_version: u16, frame_type: u8, stream_id: u8, seq: u64) -> [u8; 12] {
    let mut aad = [0u8; 12];
    aad[0..2].copy_from_slice(&protocol_version.to_be_bytes());
    aad[2] = frame_type;
    aad[3] = stream_id;
    aad[4..12].copy_from_slice(&seq.to_be_bytes());
    aad
}
