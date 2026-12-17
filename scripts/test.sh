#!/usr/bin/env bash
# Compile the platform-independent client against Android's org.json implementation.
set -euo pipefail
cd "$(dirname "$0")/.."
json=${ANDROID_JSON_JAR:-/usr/share/java/com.android.json.jar}
[[ -r $json ]] || { echo 'Install libandroid-json-java or set ANDROID_JSON_JAR.' >&2; exit 1; }
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
src=android/java/dev/pocket/cli
if [[ ! -r out/work/Pins.java || scripts/runtime.py -nt out/work/Pins.java || android/AndroidManifest.xml -nt out/work/Pins.java ]]; then
    python3 scripts/runtime.py prepare out/work
fi
javac --release 17 -encoding UTF-8 -d "$d" -cp "$json" out/work/Pins.java "$src"/{RuntimeFiles,Wire,LoginFailure,SampleRead,Session,StreamRevealText,LocalDnsTunnel,Items}.java tests/Checks.java
args=()
if [[ ${1:-} == --live ]]; then
    [[ $(uname -m) == aarch64 ]] || { echo 'The live test requires Linux aarch64.' >&2; exit 1; }
    # Only run the pinned CLI, never use the caller's config, login or project.
    for name in codex bwrap; do ln -s "$PWD/out/work/$name" "$d/lib$name.so"; done
    args=("$d" "$d/profile")
fi
java -cp "$d:$json" dev.pocket.cli.Checks "${args[@]}"
mkdir -p "$d/trace"
javac --release 17 -encoding UTF-8 -d "$d/trace" -cp "$json" out/work/Pins.java "$src"/{Wire,LoginFailure,SampleRead,Session,StreamRevealText,LocalDnsTunnel,Items}.java tests/Trace.java
java -Djava.io.tmpdir="$d/trace" -cp "$d/trace:$json" dev.pocket.cli.Trace
