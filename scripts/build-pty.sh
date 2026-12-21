#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}
ndk=${ANDROID_NDK_HOME:-$(ls -d "$sdk"/ndk/* | sort -V | tail -1)}
pre=$(ls -d "$ndk"/toolchains/llvm/prebuilt/* | head -1)
flags=(-fPIE -pie -O2 -Wl,-z,relro,-z,now,-z,noexecstack,-z,max-page-size=16384)
if [[ $(uname -m) == aarch64 && -x $PWD/cache/sdk/usr/lib/llvm-18/bin/clang ]]; then
    tools=$PWD/cache/sdk/usr/lib/llvm-18/bin
    export LD_LIBRARY_PATH="$PWD/cache/sdk/usr/lib/aarch64-linux-gnu:$PWD/cache/sdk/usr/lib/llvm-18/lib"
    driver=("$tools/clang" --target=aarch64-linux-android28 -rtlib=compiler-rt -unwindlib=libunwind --sysroot="$pre/sysroot" -fuse-ld=lld -B"$tools" -resource-dir="$(ls -d "$pre"/lib/clang/*|tail -1)")
else
    driver=("${CC_ANDROID:-$pre/bin/aarch64-linux-android28-clang}")
fi
"${driver[@]}" "${flags[@]}" android/native/ptyhost.c -o "$1"
if [[ $# -gt 1 ]]; then
    dst=$2
    for spec in execshim:exec-shim enosys:seccomp-enosys nodump:nodump; do
        "${driver[@]}" -O2 -shared -fPIC -nostdlib -fno-stack-protector -Wl,-z,relro,-z,now,-z,noexecstack,-z,max-page-size=16384,--hash-style=both -o "$dst/libcc${spec%:*}.so" "android/native/${spec#*:}.c"
    done
    "${driver[@]}" -DBIONIC -O2 -shared -fPIC -fno-stack-protector -Wl,-z,relro,-z,now,-z,noexecstack,-z,max-page-size=16384,--hash-style=both -o "$dst/libccexecshimb.so" android/native/exec-shim.c -ldl
    "${driver[@]}" "${flags[@]}" android/native/loader-run.c -o "$dst/libccrun.so"
    "${driver[@]}" "${flags[@]}" android/native/seccomp-enosys-run.c -o "$dst/libccenosysrun.so"
fi
