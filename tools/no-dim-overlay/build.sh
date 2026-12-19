#!/bin/sh
# Builds the no-dim overlay and its Magisk module (runs in CI, needs the SDK).
set -eu
cd "$(dirname "$0")"
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
JAR=$(ls -d "$ANDROID_HOME"/platforms/android-* | sort -V | tail -1)/android.jar
rm -rf build && mkdir -p build/module/system/product/overlay
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/unsigned.apk --manifest AndroidManifest.xml -I "$JAR" --min-sdk-version 29 --target-sdk-version 37 build/res.zip
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
"$BT/apksigner" sign --ks ../../app/fork-debug.keystore --ks-pass pass:android --key-pass pass:android \
  --out build/module/system/product/overlay/PapelNoDim.apk build/aligned.apk
cp -r module/. build/module/
(cd build/module && zip -qr ../papel-nodim.zip .)
echo "built tools/no-dim-overlay/build/papel-nodim.zip"
