#!/bin/bash
# Prova automatica dell'app su emulatore Android 10 (1024x600)
set -x
adb wait-for-device
adb shell wm density 160
adb shell settings put secure location_mode 3
adb install -r fakecan.apk || echo 'finto CANBUS non installato'
# prova di aggiornamento: l'ultima app pubblicata con la firma fissa (app 20) deve poter essere sostituita dalla nuova senza disinstallare
mkdir -p test/shots
if curl -sSLfo /tmp/prev.apk https://github.com/formazionespecialolympics-prog/passat-dashboard/releases/download/app/passat-dashboard-app20.apk && adb install -r /tmp/prev.apk | grep -q Success; then
  if adb install -r passat-dashboard.apk | tee /tmp/upd.txt | grep -q Success; then echo 'OK installata sopra app 20' > test/shots/aggiornamento.txt; else echo "FALLITO $(cat /tmp/upd.txt)" > test/shots/aggiornamento.txt; fi
else echo 'FALLITO app 20 non installabile per la prova' > test/shots/aggiornamento.txt; fi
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
