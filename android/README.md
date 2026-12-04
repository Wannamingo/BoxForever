# Building BoxForever 3.1.4 for Android

Use the [`boxforever-v3.1.4` tag](https://github.com/Wannamingo/BoxForever/tree/boxforever-v3.1.4) for the instructions below. The `master` branch currently contains the 2.0.0 Android sources. Check out the tag before initializing submodules:

```sh
git checkout --detach boxforever-v3.1.4
```

BoxForever 3.1.4 uses Android version code 58 and the release application ID `io.github.wannamingo.boxforever` by default. `assembleDebug` appends `.debug`. The optional `-PboxForeverBridge=true` builds the legacy updater bridge (1.9.1, version code 42) with a different default application ID, `com.rfandango.haku_x` for release builds.

The app (this directory) builds no native code itself: it packs the native
core's libraries from `app/src/main/jniLibs`. Build the core first, copy its
libraries in, then build the APK.

## Toolchain

- Android SDK 36, Build Tools 36.1.0
- NDK 29.0.14206865
- CMake 3.20 or later, Ninja
- JDK 21

## Sources

- `external/fex` uses the [`hakuX` branch of `rfandango/FEX`](https://github.com/rfandango/FEX/tree/hakuX) in `.gitmodules`. The command below checks out the FEX commit pinned by the BoxForever tag (`52018bf46a8279b22bce738548ab3f40db467064`). Initialize the nested dependencies with:

  ```
  git submodule update --init external/fex
  git -C external/fex submodule update --init External/fmt External/range-v3 \
    External/rpmalloc External/unordered_dense External/xxhash Source/Common/cpp-optparse
  ```

  CMake `HAKUX_FEX_DIR` names another checkout instead.
- The core's third-party sources, outside the repository (CMake `NC_DEPS`):

| Path in `NC_DEPS` | Revision |
|---|---|
| `volk` | 1.4.304 |
| `glslang` | 16.1.0 |
| `spirv_reflect` | vulkan-sdk-1.4.328.0 |
| `vma` | v3.3.0 |
| `SDL3` | release-3.4.18 |
| `adrenotools` | 8fae8ce, with `tools/native/adrenotools-kgsl-context-priority.patch` applied (`git apply`): the KGSL draw context priority hook |
| `root/subprojects/nv2a_vsh_cpu` | 561fe80 |
| `libslirp` | 4.9.7 ([upstream source](https://gitlab.freedesktop.org/slirp/libslirp/-/tree/v4.9.7)), unmodified: the network's NAT (`native/net/nat.c`) |

## Steps

From the repository root:

```
cmake -S native -B build/native/core -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE=<ndk>/build/cmake/android.toolchain.cmake \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DCMAKE_BUILD_TYPE=Release \
  -DNC_DEPS=<native-deps>
ninja -C build/native/core hakuxcore boxforever_chd boxforever_xdelta
bash tools/native/app-libs.sh
cd android
./gradlew assembleDebug
```

`app-libs.sh` copies the core, CHD reader, xdelta, SDL3 and adrenotools' hook libraries into
`app/src/main/jniLibs`, stripped. Run it again after each core build: the
APK packs whatever is there.

A release build (`assembleRelease`) is signed with the keystore that
`key.properties` names (`storeFile`, `storePassword`, `keyAlias`,
`keyPassword`).

For the release build with Slang preset import, follow the [librashader build steps](../docs/LIBRETRO_SLANG.md).

## Host tests

The HLE layer's pure modules have host tests (any C compiler with CMake):

```
cmake -S tests/hle -B build/hle-tests -G Ninja
ninja -C build/hle-tests
cd build/hle-tests && ctest
```

## Debug builds

Debug builds also carry the Khronos validation layer, which Android loads
on request (see [app/src/debug/jniLibs/arm64-v8a/README.md](app/src/debug/jniLibs/arm64-v8a/README.md)).
