#!/bin/bash
set -eu
if test -d .cargo-home; then
 export CARGO_HOME=$PWD/.cargo-home RUSTUP_HOME=$PWD/.rustup PATH=$PWD/.cargo-home/bin:$PATH
fi
if [[ ${1:-} == host ]]; then
 exec cargo build --locked --manifest-path native/Cargo.toml
fi
bin=${ANDROID_HOME:?}/ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/bin
for pair in aarch64:arm64-v8a x86_64:x86_64; do
 target=${pair%:*}-linux-android
 dir=app/build/rust/${pair#*:}
 mkdir -p "$dir"
 RUSTFLAGS="-C linker=$bin/${target}28-clang -C link-arg=-Wl,-z,max-page-size=16384" cargo build --manifest-path native/Cargo.toml --locked --release --target "$target"
 cp native/target/"$target"/release/libpinbridge.so "$dir/"
done
