use std::fmt;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Error)]
pub enum ZincError {
    InvalidArgument { message: String },
    InvalidPath { message: String },
    InsufficientSpace { required: u64, available: u64 },
    Crypto { message: String },
    Io { message: String },
    Protocol { message: String },
    HashMismatch { file_name: String },
    Rejected,
    Cancelled,
}

impl fmt::Display for ZincError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            ZincError::InvalidArgument { message } => write!(f, "invalid argument: {message}"),
            ZincError::InvalidPath { message } => write!(f, "invalid path: {message}"),
            ZincError::InsufficientSpace { required, available } => {
                write!(f, "insufficient space: need {required} bytes, have {available}")
            }
            ZincError::Crypto { message } => write!(f, "crypto error: {message}"),
            ZincError::Io { message } => write!(f, "io error: {message}"),
            ZincError::Protocol { message } => write!(f, "protocol error: {message}"),
            ZincError::HashMismatch { file_name } => write!(f, "blake3 mismatch for {file_name}"),
            ZincError::Rejected => write!(f, "transfer rejected by receiver"),
            ZincError::Cancelled => write!(f, "transfer cancelled"),
        }
    }
}

impl std::error::Error for ZincError {}

impl From<std::io::Error> for ZincError {
    fn from(err: std::io::Error) -> Self {
        ZincError::Io {
            message: err.to_string(),
        }
    }
}
