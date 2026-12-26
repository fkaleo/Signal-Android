#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-only
# Only the engine is built into the app. No model files are build inputs.
set -euo pipefail
cd "$(dirname "$0")"
out="$PWD/../build/tinyasr"
mkdir -p "$out"/{assets,jniLibs/arm64-v8a}
crate="$out/tinyasr-0.1.0.crate"
if [[ ! -f "$crate" ]]; then
  curl -fsSL https://static.crates.io/crates/tinyasr/tinyasr-0.1.0.crate -o "$crate.part"
  mv "$crate.part" "$crate"
fi
echo "535bb570b41437c9e33f180bcd2a36182c0c6a312b115cfb6cdaa7f48ab85a22  $crate" | shasum -a 256 -c -
tar -xzf "$crate" -C "$out"
src="$out/tinyasr-0.1.0"
# Apply to the freshly unpacked, checksum-pinned crate only.
patch -s -d "$src" -p1 < tinyasr-stream.patch
cp stream.rs "$src/src/signal_stream.rs"
printf '\n#[path = "signal_stream.rs"] mod signal_stream;\n' >> "$src/src/ffi.rs"
cp "$src/LICENSE" "$out/assets/tinyasr-GPL-3.0.txt"
args=(--manifest-path "$src/Cargo.toml" --locked --offline --release --features c-api)
if [[ "${1:-}" == host ]]; then
  cargo build "${args[@]}"
  clang -shared -O2 -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/darwin" -I"$src/include" \
    bridge.c "$src/target/release/libtinyasr.a" -o "$out/libsignal_tinyasr.dylib"
else
  cargo build "${args[@]}" --target aarch64-linux-android
  cc=("${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/"*/bin/aarch64-linux-android23-clang)
  "${cc[0]}" -shared -fPIC -O2 -Wl,-z,defs,-z,max-page-size=16384,--exclude-libs,ALL -I"$src/include" \
    bridge.c "$src/target/aarch64-linux-android/release/libtinyasr.a" -ldl -llog -lm \
    -o "$out/jniLibs/arm64-v8a/libsignal_tinyasr.so"
fi
