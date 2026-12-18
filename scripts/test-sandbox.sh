#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
apk=${1:?Pass a verified Pocket CLI APK}
json=${ANDROID_JSON_JAR:-/usr/share/java/com.android.json.jar}
[[ -e out/work/classes/ai/codexia/LinuxVm.class && -r $json && $(uname -m) == aarch64 ]]
export VMHOST=${VMHOST:-$PWD/cache/sbox/vmhost}
if [[ ! -x "$VMHOST/usr/bin/qemu-system-aarch64" ]]; then VMHOST=/; fi
test -x "$VMHOST/usr/bin/qemu-system-aarch64"
python3 scripts/runtime.py verify "$apk"
d=$(mktemp -d);trap 'rm -rf "$d"' EXIT
cp="$d:out/work/classes:$json"
javac --release 17 -encoding UTF-8 -cp "$cp" -d "$d" tests/VmFixture.java tests/WorkCopyFixture.java
timeout 245 python3 -u tests/sandbox_roundtrip.py "$apk" "$cp"
timeout 420 python3 -u tests/workcopy_roundtrip.py "$apk" "$cp"
