use crate::error::ZincError;
use aws_lc_rs::aead::{Aad, LessSafeKey, Nonce, UnboundKey, AES_256_GCM, NONCE_LEN};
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
        message: "failed to generate random session key".into(),
    })?;
    Ok(key)
}

/// Derives a unique AES-256-GCM key bound to session, stream ID, and direction.
pub fn derive_stream_key(
    session_key: &[u8],
    stream_id: u8,
    direction: Direction,
) -> Result<[u8; SESSION_KEY_LEN], ZincError> {
    if session_key.len() != SESSION_KEY_LEN {
        return Err(ZincError::InvalidArgument {
            message: format!("session key must be {SESSION_KEY_LEN} bytes"),
        });
    }

    let salt = Salt::new(HKDF_SHA256, b"zincdrop-v1-salt");
    let prk = salt.extract(session_key);
    let info_str = format!("zincdrop/v1/aes256gcm/s{stream_id}/d{}", direction as u8);
    let info = [info_str.as_bytes()];
    let okm = prk
        .expand(&info, Aes256KeyLen)
        .map_err(|_| ZincError::Crypto {
            message: "HKDF expand failed".into(),
        })?;

    let mut out = [0u8; SESSION_KEY_LEN];
    okm.fill(&mut out).map_err(|_| ZincError::Crypto {
        message: "HKDF fill failed".into(),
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
    pub fn new(
        session_key: &[u8],
        stream_id: u8,
        direction: Direction,
    ) -> Result<Self, ZincError> {
        let raw = derive_stream_key(session_key, stream_id, direction)?;
        let unbound = UnboundKey::new(&AES_256_GCM, &raw).map_err(|_| ZincError::Crypto {
            message: "invalid AES-256-GCM key".into(),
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
                message: "nonce counter exhausted".into(),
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
                message: "AES-256-GCM seal failed".into(),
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
                message: "AES-256-GCM authentication failed".into(),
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
