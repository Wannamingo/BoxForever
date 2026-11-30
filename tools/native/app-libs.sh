#!/usr/bin/env bash
# Stages the native core, CHD reader, xdelta, SDL3 and Vulkan hooks in jniLibs
# for Gradle to package.
# They are build outputs (gitignored), refreshed by running this after
# `cmake --build build/native/core --target hakuxcore boxforever_chd boxforever_xdelta`.
#
#   tools/native/app-libs.sh [native build dir]
set -euo pipefail
here=$(cd "$(dirname "$0")/../.." && pwd)
build=${1:-$here/build/native/core}
ndk=${ANDROID_NDK:-/c/Users/USER/AppData/Local/Android/Sdk/ndk/29.0.14206865}
strip="$ndk/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-strip.exe"
out="$here/android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$out"
for target in hakuxcore boxforever_chd boxforever_xdelta; do
  "$strip" -o "$out/lib$target.so" "$build/lib$target.so"
done
"$strip" -o "$out/libSDL3.so" "$build/sdl3/libSDL3.so"
# adrenotools' hook libraries: custom Vulkan drivers (Turnip) load through
# them from the app's native library directory.
for h in main_hook file_redirect_hook gsl_alloc_hook kgsl_context_hook hook_impl; do
  if [ -f "$build/adrenotools/src/hook/lib$h.so" ]; then
    "$strip" -o "$out/lib$h.so" "$build/adrenotools/src/hook/lib$h.so"
  fi
done
ls -la "$out"
