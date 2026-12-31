#!/usr/bin/env bash
set -euo pipefail
engine=$(cd "${1:-$HOME/Documents/emudroidlite}" && pwd)
cd "$(dirname "$0")/../../.."
ndk="${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/ndk/28.2.13676358}"
tools=$(find "$ndk/toolchains/llvm/prebuilt" -mindepth 1 -maxdepth 1 -type d | head -1)/bin
export CC_aarch64_linux_android="$tools/aarch64-linux-android31-clang"
export AR_aarch64_linux_android="$tools/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC_aarch64_linux_android"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
dir=build/emudroid-native
mkdir -p "$dir"
mkdir -p "$dir/src/os"
cp runtime/emudroidlite/native/{Cargo.toml,Cargo.lock} "$dir/"
cp runtime/emudroidlite/native/src/*.rs "$dir/src/"
ln -sfn "$engine" "$dir/engine"
patch -s -o "$dir/src/fs.rs" "$engine/web/src/fs.rs" < runtime/emudroidlite/native/fs.patch
cp "$engine/host/src/net.rs" "$dir/src/"
cp "$engine"/host/src/unix/{sock,bell}.rs "$dir/src/os/"
cargo build --locked --release --target aarch64-linux-android --manifest-path "$dir/Cargo.toml"
mkdir -p "$dir/libs/arm64-v8a"
"$tools/llvm-strip" -o "$dir/libs/arm64-v8a/libemudroid_preview.so" "$dir/target/aarch64-linux-android/release/emudroid-preview"
