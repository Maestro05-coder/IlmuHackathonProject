#!/usr/bin/env bash
# Build photocleaner-core for Android and place the .so files into the
# app's jniLibs. Requires: cargo/rustup with android targets, and the
# Android NDK under $ANDROID_HOME/ndk/<version>.
set -euo pipefail

cd "$(dirname "$0")/../rust/photocleaner-core"

ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
NDK="$(ls -d "$ANDROID_HOME"/ndk/* 2>/dev/null | sort -V | tail -1)"
[ -n "$NDK" ] || { echo "No NDK found under $ANDROID_HOME/ndk"; exit 1; }
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"

export PATH="$HOME/.cargo/bin:$PATH"
# WHY rustup target add: idempotent no-op where targets exist; CI runners
# ship cargo without the Android targets, and a missing target fails the
# cross-compile with E0463 ("can't find crate for `std`").
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$TOOLCHAIN/aarch64-linux-android26-clang"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$TOOLCHAIN/armv7a-linux-androideabi26-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$TOOLCHAIN/x86_64-linux-android26-clang"

cargo build --release --target aarch64-linux-android
cargo build --release --target armv7-linux-androideabi
cargo build --release --target x86_64-linux-android

ROOT="$(cd ../.. && pwd)"
for pair in aarch64-linux-android:arm64-v8a armv7-linux-androideabi:armeabi-v7a x86_64-linux-android:x86_64; do
    src="../target/${pair%%:*}/release/libphotocleaner_core.so"
    dst="$ROOT/android/app/src/main/jniLibs/${pair##*:}"
    mkdir -p "$dst"
    cp "$src" "$dst/"
done
echo "Rust .so files copied to android/app/src/main/jniLibs/"
