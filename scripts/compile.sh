#!/usr/bin/env bash
set -eu
out=out/work
find android/java "$out/gen" -name '*.java' > "$out/sources"
javac -J-Xmx1600m --release 17 -encoding UTF-8 -nowarn -cp "$1:third_party/androidx/jars/*:third_party/shizuku/*" -d "$out/classes" "$out/Pins.java" @"$out/sources"
