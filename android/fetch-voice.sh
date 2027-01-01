#!/bin/bash
# Scarica la voce neurale offline di Nova (Piper "paola" italiano via sherpa-onnx) e le librerie native, e le mette dove le prende gradle.
# Uso: bash android/fetch-voice.sh [test]   ("test" aggiunge anche la libreria x86_64 per l'emulatore)
# Nulla di tutto questo è nel repository (pesa ~150 MB): lo scarica ogni build, con controllo dell'impronta SHA-256.
set -euo pipefail
cd "$(dirname "$0")/app"
V=1.12.40
AAR_SHA=a7699d6a2e638a38791b2459cb0099c7577e6e5fca6b8ae916742c872a618b82
KOK_SHA=986f8279096a8feeba7debbb229c9d878cb52caed46ad53279b2a0557bf121d7
MOD_SHA=7541f75778afa164e44e34baaef63befad7698595df26a95ca944b63ef1a16b4
T=$(mktemp -d)
curl -sSL --retry 3 -o "$T/so.aar" "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$V/sherpa-onnx-$V.aar"
echo "$AAR_SHA  $T/so.aar" | sha256sum -c -
curl -sSL --retry 3 -o "$T/m.tar.bz2" "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-it_IT-paola-medium.tar.bz2"
echo "$MOD_SHA  $T/m.tar.bz2" | sha256sum -c -
mkdir -p libs src/main/jniLibs
(cd "$T" && mkdir aar && cd aar && unzip -oq ../so.aar)
cp "$T/aar/classes.jar" libs/sherpa-onnx.jar
ABIS="arm64-v8a armeabi-v7a"; [ "${1:-}" = "test" ] && ABIS="$ABIS x86_64"
for a in $ABIS; do mkdir -p "src/main/jniLibs/$a"; cp "$T/aar/jni/$a/libonnxruntime.so" "$T/aar/jni/$a/libsherpa-onnx-jni.so" "src/main/jniLibs/$a/"; done
(cd "$T" && tar xjf m.tar.bz2)
M="$T/vits-piper-it_IT-paola-medium"; D=src/main/assets/nova
rm -rf "$D"; mkdir -p "$D/espeak-ng-data"
cp "$M/it_IT-paola-medium.onnx" "$D/model.onnx"; cp "$M/tokens.txt" "$D/tokens.txt"
# dati di espeak: solo italiano e inglese (le altre lingue pesano e non servono)
for f in "$M"/espeak-ng-data/*; do b=$(basename "$f"); case "$b" in *_dict) case "$b" in it_dict|en_dict) cp "$f" "$D/espeak-ng-data/";; esac;; *) cp -r "$f" "$D/espeak-ng-data/";; esac; done
(cd "$D" && find . -type f ! -name files.txt | sed 's|^\./||' | sort > files.txt)
du -sh "$D" libs src/main/jniLibs
# seconda voce (opzionale, scelta in Impostazioni): Kokoro int8 "Sara" (italiano), Apache 2.0
curl -sSL --retry 3 -o "$T/k.tar.bz2" "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2"
echo "$KOK_SHA  $T/k.tar.bz2" | sha256sum -c -
(cd "$T" && tar xjf k.tar.bz2)
K="$T/kokoro-int8-multi-lang-v1_0"; D2=src/main/assets/nova-sara
rm -rf "$D2"; mkdir -p "$D2/espeak-ng-data"
cp "$K/model.int8.onnx" "$K/voices.bin" "$K/tokens.txt" "$D2/"
for f in "$K"/espeak-ng-data/*; do b=$(basename "$f"); case "$b" in *_dict) case "$b" in it_dict|en_dict) cp "$f" "$D2/espeak-ng-data/";; esac;; *) cp -r "$f" "$D2/espeak-ng-data/";; esac; done
(cd "$D2" && find . -type f ! -name files.txt | sed 's|^\./||' | sort > files.txt)
du -sh "$D2"
