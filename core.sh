#!/bin/sh
# Builds the Rust part for every processor. Needs cargo with the Android targets. $CARGO can name a script that starts it.
cd "$(dirname "$0")"; . "${ANDROID_TOOLS:-../android-tools}/env.sh"
B=$(cygpath -m "$T/sdk/ndk/toolchains/llvm/prebuilt/windows-x86_64/bin")
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$B/aarch64-linux-android29-clang.cmd" CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$B/x86_64-linux-android29-clang.cmd" CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$B/armv7a-linux-androideabi29-clang.cmd"
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384 --remap-path-prefix=$USERPROFILE=."
cd core; ${CARGO:+bash "$CARGO"} cargo build --release --lib --target aarch64-linux-android --target x86_64-linux-android --target armv7-linux-androideabi
