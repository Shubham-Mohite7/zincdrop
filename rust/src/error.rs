use std::fmt;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Error)]
pub enum ZincError {
    InvalidArgument { reason: String },
    InvalidPath { reason: String },
    InsufficientSpace { required: u64, available: u64 },
    Crypto { reason: String },
    Io { reason: String },
    Protocol { reason: String },
    HashMismatch { file_name: String },
    InvalidPin,
    Rejected,
    Cancelled,
}

impl fmt::Display for ZincError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ZincError::InvalidArgument { reason } => write!(f, "invalid argument: {reason}"),
            ZincError::InvalidPath { reason } => write!(f, "invalid path: {reason}"),
            ZincError::InsufficientSpace {
                required,
                available,
            } => {
                write!(
                    f,
                    "insufficient space: need {required} bytes, have {available}"
                )
            }
            ZincError::Crypto { reason } => write!(f, "crypto error: {reason}"),
            ZincError::Io { reason } => write!(f, "io error: {reason}"),
            ZincError::Protocol { reason } => write!(f, "protocol error: {reason}"),
            ZincError::HashMismatch { file_name } => write!(f, "blake3 mismatch for {file_name}"),
            ZincError::InvalidPin => write!(f, "incorrect security pin"),
            ZincError::Rejected => write!(f, "transfer rejected by receiver"),
            ZincError::Cancelled => write!(f, "transfer cancelled"),
        }
    }
}

impl std::error::Error for ZincError {}

impl From<std::io::Error> for ZincError {
    fn from(err: std::io::Error) -> Self {
        ZincError::Io {
            reason: err.to_string(),
        }
    }
}
