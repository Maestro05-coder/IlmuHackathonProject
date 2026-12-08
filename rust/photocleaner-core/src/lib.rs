//! photocleaner-core
//!
//! Pure-compute Rust core for the photo review app. Never touches Android
//! APIs: inputs are thumbnail pixel buffers, metadata, and embedding
//! vectors only. All thresholds live in [`config`]; all errors in [`error`].

pub mod config;
pub mod duplicates;
pub mod error;
pub mod ffi;
pub mod hashing;
pub mod heuristics;
pub mod quality;
pub mod rerank;
pub mod scoring;
pub mod similarity;

uniffi::setup_scaffolding!("photocleaner");

#[cfg(test)]
mod smoke_tests {
    /// Smoke test: the crate links, error type works, config is reachable.
    #[test]
    fn crate_compiles_and_core_types_work() {
        let err = crate::error::CoreError::EmptyInput;
        assert_eq!(err.to_string(), "input buffer is empty");
        assert!(crate::config::DHASH_BIT_COUNT <= u64::BITS as usize);
    }
}
