#!/bin/bash
# Prova automatica dell'app su emulatore Android 10 (1024x600)
set -x
adb wait-for-device
adb shell wm density 160
adb shell settings put secure location_mode 3
adb install -r fakecan.apk || echo 'finto CANBUS non installato'
adb install -r passat-dashboard.apk
cd test
export PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
npm init -y >/dev/null
npm i --no-save ws@8 >/dev/null 2>&1
timeout 900 node emu.js || echo "TEST FALLITO"
adb exec-out screencap -p > shots/99-fine.png || true
adb logcat -d | grep -iE 'chromium|passat|AndroidRuntime' | tail -80 > shots/logcat.txt || true
ls -la shots
