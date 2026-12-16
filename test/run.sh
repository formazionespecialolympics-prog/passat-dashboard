#!/bin/bash
# Prova automatica dell'app su emulatore Android 10 (1024x600)
set -x
adb wait-for-device
adb shell wm size 1024x600
adb shell wm density 160
adb shell settings put secure location_mode 3
adb install -r -g passat-dashboard.apk
cd test
export PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
npm init -y >/dev/null
npm i --no-save playwright@1.49.1 >/dev/null 2>&1
node emu.js || echo "TEST FALLITO"
ls -la shots
