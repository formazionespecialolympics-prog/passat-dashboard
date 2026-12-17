#!/bin/bash
# Prova automatica dell'app su emulatore Android 10 (1024x600)
set -x
adb wait-for-device
adb shell wm density 160
adb shell settings put secure location_mode 3
adb install -r fakecan.apk || echo 'finto CANBUS non installato'
adb install -r passat-dashboard.apk
# finta webcam F-Vision: il file VSFILE cambia due volte al secondo
adb shell mkdir -p /sdcard/Download/dvrtest
adb push test/dvr/vs0.bin /data/local/tmp/vs0.bin; adb push test/dvr/vs1.bin /data/local/tmp/vs1.bin
adb shell 'nohup sh -c "while true; do cp /data/local/tmp/vs0.bin /sdcard/Download/dvrtest/VSFILE; sleep 0.5; cp /data/local/tmp/vs1.bin /sdcard/Download/dvrtest/VSFILE; sleep 0.5; done" >/dev/null 2>&1 &'
cd test
export PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
npm init -y >/dev/null
npm i --no-save ws@8 >/dev/null 2>&1
timeout 900 node emu.js || echo "TEST FALLITO"
adb exec-out screencap -p > shots/99-fine.png || true
adb logcat -d | grep -iE 'chromium|passat|AndroidRuntime' | tail -80 > shots/logcat.txt || true
adb logcat -d | grep -E 'GrantPermissions|ActivityTaskManager|AutoStart|PermissionController|ActivityManager: (Start|Kill)' | tail -120 > shots/logcat-permessi.txt || true
ls -la shots
