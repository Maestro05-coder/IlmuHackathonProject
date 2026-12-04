//! Error type shared by the whole crate, defined early so later phases
//! don't churn on error plumbing.

use std::fmt;

/// Errors produced by the core.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Error)]
#[uniffi(flat_error)]
pub enum CoreError {
    /// A pixel buffer had dimensions that don't match its declared size,
    /// or is empty where content is required.
    InvalidDimensions { expected: usize, actual: usize },
    /// A vector had a different length than required (e.g. embedding dims).
    DimensionMismatch { expected: usize, actual: usize },
    /// The buffer was empty.
    EmptyInput,
}

impl fmt::Display for CoreError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            CoreError::InvalidDimensions { expected, actual } => {
                write!(f, "invalid dimensions: expected {expected}, got {actual}")
            }
            CoreError::DimensionMismatch { expected, actual } => {
                write!(f, "dimension mismatch: expected {expected}, got {actual}")
            }
            CoreError::EmptyInput => write!(f, "input buffer is empty"),
        }
    }
}

impl std::error::Error for CoreError {}
