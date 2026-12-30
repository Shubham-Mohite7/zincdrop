#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RUST_DIR="$ROOT_DIR/rust"
JNI_DIR="$ROOT_DIR/app/src/main/jniLibs"
BINDINGS_DIR="$ROOT_DIR/app/src/main/java"

export PATH="$HOME/.cargo/bin:$PATH"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$HOME/Library/Android/sdk/ndk/29.0.14206865}"

echo "Building zincdrop_core for arm64-v8a..."
cd "$RUST_DIR"
cargo ndk -t arm64-v8a -o "$JNI_DIR" build --release

echo "Generating Kotlin UniFFI bindings..."
cargo build --lib
HOST_LIB="$RUST_DIR/target/debug/libzincdrop_core.dylib"
if [ ! -f "$HOST_LIB" ]; then
    HOST_LIB="$RUST_DIR/target/debug/libzincdrop_core.so"
fi
cargo run --bin uniffi-bindgen generate \
    --library "$HOST_LIB" \
    --language kotlin \
    --no-format \
    --out-dir "$BINDINGS_DIR"

echo "Done. Native library placed in $JNI_DIR/arm64-v8a/"
