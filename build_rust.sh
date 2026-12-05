#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUST_CRATE_DIR="${SCRIPT_DIR}/cleanapk_core"
JNI_LIBS_DIR="${SCRIPT_DIR}/app/src/main/jniLibs"

# Ensure Android Rust targets are installed
rustup target add aarch64-linux-android x86_64-linux-android

# Ensure cargo-ndk is available
if ! command -v cargo-ndk >/dev/null 2>&1; then
    echo "cargo-ndk not found. Install with: cargo install cargo-ndk"
    exit 1
fi

mkdir -p "${JNI_LIBS_DIR}"

echo "Building cleanapk_core for arm64-v8a and x86_64..."
cargo ndk \
    --manifest-path "${RUST_CRATE_DIR}/Cargo.toml" \
    -t arm64-v8a \
    -t x86_64 \
    -o "${JNI_LIBS_DIR}" \
    build --release

echo "Built libraries:"
find "${JNI_LIBS_DIR}" -name "libcleanapk_core.so" -print
