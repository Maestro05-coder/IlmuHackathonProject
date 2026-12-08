//! Bindings generator binary: `cargo run --bin uniffi-bindgen -- generate
//! --library <lib> --language kotlin --out-dir ../bindings`.
fn main() {
    uniffi::uniffi_bindgen_main()
}
