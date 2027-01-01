#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
python3 -B tests/check.py
javac -d "$tmp" devices/duo/KuuImageProfile.java framework/KuuImage{Guard,Links,Copy,Switch}.java tests/KuuImageTest.java
java -cp "$tmp" com.android.server.usb.KuuImageTest
echo "USB state machine, link targets and copy checks passed"
kotlinc app/src/InitialHandshake.kt tests/InitialHandshakeTest.kt -include-runtime -d "$tmp/hint.jar"
java -jar "$tmp/hint.jar"
echo "Initial connection indicator checks passed"
