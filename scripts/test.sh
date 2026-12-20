#!/usr/bin/env bash
# Compile the platform-independent client against Android's org.json implementation.
set -euo pipefail
cd "$(dirname "$0")/.."
json=${ANDROID_JSON_JAR:-/usr/share/java/com.android.json.jar}
[[ -r $json ]] || { echo 'Install libandroid-json-java or set ANDROID_JSON_JAR.' >&2; exit 1; }
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
src=android/java/ai/codexia
if [[ ${1:-} == --providers ]]; then
    # Run after a build. Only the explicit --live mode starts the pinned local binary. No model turn.
    cp="out/work/classes:$json"
    javac --release 17 -encoding UTF-8 -cp "$cp" -d "$d" tests/{ProviderContract,ProviderDiscoveryContract}.java
    args=()
    if [[ ${2:-} == --live ]]; then
        expected=$(python3 -c 'import json;print(json.load(open("scripts/codex-pins.json"))["files"]["codex"][1])')
        printf '%s  out/work/codex\n' "$expected" | sha256sum -c -
        args=(out/work/codex "$d")
    fi
    timeout 25 java -cp "$d:$cp" ai.codexia.ProviderContract "${args[@]}"
    timeout 20 java -cp "$d:$cp" ai.codexia.ProviderDiscoveryContract
    node tests/providers-contract.mjs
    exit 0
fi
python3 scripts/prompts.py test --out "$d"
node tests/turn-input-contract.mjs
if [[ ! -r out/work/Pins.java || scripts/runtime.py -nt out/work/Pins.java || android/AndroidManifest.xml -nt out/work/Pins.java ]]; then
    python3 scripts/runtime.py prepare out/work
fi
javac --release 17 -encoding UTF-8 -d "$d" -cp "$json" out/work/Pins.java "$d/Prompts.java" "$d/TestPrompts.java" "$src"/{RuntimeFiles,ProviderConfig,AndroidCommand,AttachmentLimits,McpRuntime,OfficialApproval,Wire,LoginFailure,SampleRead,WorkspaceFiles,ProjectScan,SaveJournal,ShellOutcome,TurnQuestion,ProjectReview,CodexTurn,Session,StreamRevealText,LocalDnsTunnel,Items}.java tests/Checks.java tests/DocumentChecks.java tests/ProjectProtocol.java
java -cp "$d:$json" ai.codexia.DocumentChecks "$d"
args=()
if [[ ${1:-} == --live ]]; then
    [[ $(uname -m) == aarch64 ]] || { echo 'The live test requires Linux aarch64.' >&2; exit 1; }
    # Only run the pinned CLI, never use the caller's config, login or project.
    mkdir -p "$d/lib"
    if [[ -n ${2:-} ]]; then
        # Verify before extraction. Do not use symlinks: Codex resolves current_exe().
        python3 - "$2" "$d/lib" <<'PYAPK'
from scripts import runtime
from pathlib import Path
import sys, zipfile, shutil
runtime.verify(sys.argv[1])
with zipfile.ZipFile(sys.argv[1]) as z:
    for tool in runtime.FILES:
        entry=runtime.lib(tool)
        target=Path(sys.argv[2])/Path(entry).name
        with z.open(entry) as src, target.open('xb') as out:
            shutil.copyfileobj(src,out,1024*1024)
        target.chmod(0o755)
PYAPK
    else
        cp out/work/codex "$d/lib/libcodex.so"
        cp out/work/bwrap "$d/lib/libbwrap.so"
        cp out/work/codex-code-mode-host "$d/lib/codex-code-mode-host"
    fi
    args=("$d/lib" "$d/profile")
fi
java -cp "$d:$json" ai.codexia.Checks "${args[@]}"
mkdir -p "$d/trace"
javac --release 17 -encoding UTF-8 -d "$d/trace" -cp "$json" out/work/Pins.java "$d/Prompts.java" "$d/TestPrompts.java" "$src"/{ProviderConfig,AndroidCommand,AttachmentLimits,McpRuntime,OfficialApproval,Wire,LoginFailure,SampleRead,WorkspaceFiles,ProjectScan,SaveJournal,ShellOutcome,TurnQuestion,ProjectReview,CodexTurn,Session,StreamRevealText,LocalDnsTunnel,Items}.java tests/Trace.java
java -Djava.io.tmpdir="$d/trace" -cp "$d/trace:$json" ai.codexia.Trace

if [[ ${1:-} == --live ]]; then
    timeout 35 python3 tests/connect_contract.py "$d/lib/libcodex.so"
    timeout 60 python3 tests/host_roundtrip.py "$d/lib/libcodex.so"
    timeout 75 python3 tests/project_roundtrip.py "$d/lib/libcodex.so" "$d:$json"
fi

if [[ -n ${2:-} && ${1:-} == --live ]]; then
    javac --release 17 -encoding UTF-8 -cp "out/work/classes:$json:${ANDROID_JAR:-}" -d "$d" tests/InstallContract.java
    java -cp "$d:out/work/classes:$json:${ANDROID_JAR:-}" ai.codexia.InstallContract "$2" "$d"
    FRAME_OUT="$d/frames.ndjson" timeout 110 python3 tests/workbench.py "$2"
    javac --release 17 -encoding UTF-8 -cp out/work/classes -d "$d" tests/NativeRenderContract.java
    java -cp "$d:out/work/classes" NativeRenderContract "$d/frames.ndjson"
fi
