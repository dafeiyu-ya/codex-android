#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
root=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/opt/android-sdk}}
bt=${BUILD_TOOLS:-$(ls -d "$root"/build-tools/* | sort -V | tail -1)}
jar=${ANDROID_JAR:-$(ls "$root"/platforms/android-*/android.jar | sort -V | tail -1)}
[[ -r $jar ]] || { echo 'Set ANDROID_JAR or install Android SDK 36+' >&2; exit 1; }
# On native ARM Linux prefer distribution binaries over x86_64 SDK executables.
if [[ $(uname -m) == aarch64 ]]; then PATH="$PATH:$bt"; else PATH="$bt:$PATH"; fi
export PATH
for bin in node javac java keytool curl python3 aapt2 d8 zipalign apksigner; do
    command -v "$bin" >/dev/null || { echo "Missing tool: $bin" >&2; exit 1; }
done
out=out/work
mkdir -p out
rm -rf "$out"
mkdir -p "$out"/{classes,dex}
python3 scripts/runtime.py prepare "$out"
python3 scripts/workbench.py "$out"
mkdir -p "$out/gen" "$out/resources"
for d in third_party/androidx/res/*; do aapt2 compile --dir "$d" -o "$out/resources/$(basename "$d").zip"; done
aapt2 compile --dir android/res -o "$out/res.zip"
res=${ANDROID_RES:-$jar}
if [[ -z ${ANDROID_RES:-} && $(uname -m) == aarch64 && -r cache/android-deps/android34.jar ]]; then
    res=cache/android-deps/android34.jar
fi
extra=androidx.recyclerview:androidx.core:androidx.core.ktx:androidx.customview.poolingcontainer:androidx.annotation.experimental:androidx.lifecycle.runtime:androidx.arch.core
aapt2 link --manifest android/AndroidManifest.xml -I "$res" -A "$out/assets" -0 otf -0 ttf -0 zip --auto-add-overlay --java "$out/gen" --extra-packages "$extra" -o "$out/base.apk" "$out/resources/"*.zip "$out/res.zip"
sha256sum -c third_party/shizuku/checksums
bash scripts/compile.sh "$jar"
find "$out/classes" -name '*.class' > "$out/classlist"
d8 --release --min-api 28 --lib "$jar" --output "$out/dex" @"$out/classlist" third_party/androidx/jars/*.jar third_party/shizuku/*.jar
python3 scripts/runtime.py pack "$out"
zipalign -f 4 "$out/base.apk" "$out/aligned.apk"
# A dedicated local test identity, never the old application's release key.
umask 077
store="${HOME:?}/.local/share/pocket-cli-test"
mkdir -p "$store"
if [[ ! -e $store/test.p12 ]]; then
    python3 -c 'import secrets; print(secrets.token_hex(24))' > "$store/pass"
    keytool -genkeypair -keystore "$store/test.p12" -alias pocket -storetype PKCS12 -keyalg RSA -keysize 3072 -validity 3650 -dname 'CN=Pocket CLI Local Test' -storepass:file "$store/pass" -noprompt
fi
version=$(python3 -c 'import xml.etree.ElementTree as ET; print(ET.parse("android/AndroidManifest.xml").getroot().attrib["{http://schemas.android.com/apk/res/android}versionName"])')
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || exit 1
apk="out/pocket-cli-$version-arm64.apk"
apksigner sign --ks "$store/test.p12" --ks-pass "file:$store/pass" --ks-key-alias pocket --out "$out/signed.apk" "$out/aligned.apk"
apksigner verify --verbose --print-certs "$out/signed.apk"
python3 scripts/runtime.py verify "$out/signed.apk"
aapt2 dump badging "$out/signed.apk" | grep -E '^(package:|sdkVersion:|targetSdkVersion:|native-code:|uses-permission:|application-label:|launchable-activity:)'
zipalign -c 4 "$out/signed.apk"
mv -f "$out/signed.apk" "$apk"
sha256sum "$apk" | tee "$apk.sha256"
