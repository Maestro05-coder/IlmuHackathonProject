package com.ilmu.photocleaner.data.rust

import uniffi.photocleaner.Core

/**
 * Thin access point to the Rust core (`libphotocleaner.so`).
 *
 * The generated UniFFI bindings load the native library through JNA, so
 * the `.so` only needs to be in `jniLibs/` — no manual
 * `System.loadLibrary` here. Built by `scripts/build-rust-android.sh`.
 */
object RustCore {
    /** Lazily constructed singleton; safe to call from any thread. */
    val core: Core by lazy { Core() }
}
