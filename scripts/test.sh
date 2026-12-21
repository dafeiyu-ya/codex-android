#!/usr/bin/env bash
# Compile the platform-independent client against Android's org.json implementation.
set -euo pipefail
cd "$(dirname "$0")/.."
json=${ANDROID_JSON_JAR:-/usr/share/java/com.android.json.jar}
[[ -r $json ]] || { echo 'Install libandroid-json-java or set ANDROID_JSON_JAR.' >&2; exit 1; }
d=$(mktemp -d)
src=android/java/ai/codexia
gen_prompts_js=0
ensure_prompts_js() {
    if [[ ! -r gateway/gw/prompts.generated.mjs ]]; then
        python3 scripts/prompts.py js --out gateway/gw
        gen_prompts_js=1
    fi
}
cleanup() {
    if [[ $gen_prompts_js -eq 1 ]]; then rm -f gateway/gw/prompts.generated.mjs; fi
    rm -rf "$d"
}
trap cleanup EXIT
if [[ ${1:-} == --stream ]]; then
    # Verify the actual Java → gateway → native block path, with deterministic public event fixtures only.
    ensure_prompts_js
    cp="out/work/classes:$json${ANDROID_JAR:+:$ANDROID_JAR}"
    javac --release 17 -encoding UTF-8 -cp "$cp" -d "$d" tests/StreamHandoffContract.java
    java -cp "$d:$cp" ai.codexia.StreamHandoffContract >"$d/frames"
    node tests/run-replay.mjs
    node tests/stream-handoff.mjs "$d/frames" "$d/patches"
    java -cp "$d:$cp" ai.codexia.StreamHandoffContract "$d/patches"
    exit 0
fi
if [[ ${1:-} == --skills-media ]]; then
    # Only local discovery, configuration and read-only image fixtures. Never sends a model request.
    ensure_prompts_js
    cp="out/work/classes:$json${ANDROID_JAR:+:$ANDROID_JAR}"
    node tests/skills-media-contract.mjs
    if [[ ${2:-} == --live ]]; then
        expected=$(python3 -c 'import json;print(json.load(open("scripts/codex-pins.json"))["files"]["codex"][1])')
        printf '%s  out/work/codex\n' "$expected" | sha256sum -c -
        javac --release 17 -encoding UTF-8 -cp "$cp" -d "$d" tests/{ProviderContract,SkillsMediaContract}.java
        timeout 40 java -cp "$d:$cp" ai.codexia.SkillsMediaContract out/work/codex "$d"
    fi
    exit 0
fi
if [[ ${1:-} == --providers ]]; then
    # Run after a build. Only the explicit --live mode starts the pinned local binary. No model turn.
    ensure_prompts_js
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
python3 scripts/prompts.py check
python3 scripts/prompts.py test --out "$d"
python3 tests/prompt_contract.py
ensure_prompts_js
node tests/turn-input-contract.mjs
node tests/session-projects.mjs
node tests/project-inputs.mjs
node tests/background-recovery.mjs
node tests/mcp-contract.mjs
if [[ ! -r out/work/Pins.java || scripts/runtime.py -nt out/work/Pins.java || android/AndroidManifest.xml -nt out/work/Pins.java ]]; then
    python3 scripts/runtime.py prepare out/work
fi
# Session uses the compiled Android workspace and provider classes. Fixtures stay outside the APK.
[[ -f out/work/classes/ai/codexia/Session.class ]] || { echo 'Build the APK before running JVM contracts.' >&2; exit 1; }
json="$json:out/work/classes${ANDROID_JAR:+:$ANDROID_JAR}"
javac --release 17 -encoding UTF-8 -d "$d" -cp "$json" "$d/TestPrompts.java" tests/{Checks,BackgroundContract,DocumentChecks,ProjectMediaContract,ProjectProtocol,AndroidCommandContract,UpdateContract,McpContract,ProviderContract,ProviderDiscoveryContract}.java
java -cp "$d:$json" ai.codexia.BackgroundContract
java -cp "$d:$json" ai.codexia.DocumentChecks "$d"
java -cp "$d:$json" ai.codexia.ProjectMediaContract "$d"
java -cp "$d:$json" ai.codexia.AndroidCommandContract
java -cp "$d:$json" ai.codexia.UpdateContract
java -cp "$d:$json" ai.codexia.McpContract
if [[ -n ${ANDROID_JAR:-} ]]; then
    javac --release 17 -encoding UTF-8 -cp "$json" -d "$d" tests/ProviderVaultContract.java
    java -cp "$d:$json" ai.codexia.ProviderVaultContract "$d"
fi
timeout 25 java -cp "$d:$json" ai.codexia.ProviderContract
timeout 20 java -cp "$d:$json" ai.codexia.ProviderDiscoveryContract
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
        python3 - <<'PYPIN'
import hashlib, json
from pathlib import Path
pins = json.load(open("scripts/codex-pins.json"))["files"]
for name, (_, want) in pins.items():
    p = Path("out/work") / name
    got = hashlib.sha256(p.read_bytes()).hexdigest()
    if got != want:
        raise SystemExit(f"SHA-256 mismatch for {p}: got {got}, expected {want}")
PYPIN
        cp out/work/codex "$d/lib/libcodex.so"
        cp out/work/bwrap "$d/lib/libbwrap.so"
        cp out/work/codex-code-mode-host "$d/lib/codex-code-mode-host"
    fi
    args=("$d/lib" "$d/profile")
fi
java -cp "$d:$json" ai.codexia.Checks "${args[@]}"
mkdir -p "$d/trace"
javac --release 17 -encoding UTF-8 -d "$d/trace" -cp "$json" tests/Trace.java
trace_args=()
if [[ ${1:-} == --account ]]; then trace_args=(--account); fi
java -Djava.io.tmpdir="$d/trace" -cp "$d/trace:$json" ai.codexia.Trace "${trace_args[@]}"

if [[ ${1:-} == --live ]]; then
    timeout 60 python3 tests/host_roundtrip.py "$d/lib/libcodex.so"
    timeout 75 python3 tests/project_roundtrip.py "$d/lib/libcodex.so" "$d:$json"
fi

if [[ -n ${2:-} && ${1:-} == --live ]]; then
    javac --release 17 -encoding UTF-8 -cp "$json" -d "$d" tests/InstallContract.java
    java -cp "$d:$json" ai.codexia.InstallContract "$2" "$d"
    FRAME_OUT="$d/frames.ndjson" timeout 110 python3 tests/workbench.py "$2"
    javac --release 17 -encoding UTF-8 -cp out/work/classes -d "$d" tests/NativeRenderContract.java
    java -cp "$d:out/work/classes" NativeRenderContract "$d/frames.ndjson"
fi
