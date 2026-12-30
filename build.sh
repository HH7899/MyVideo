#!/bin/bash
set -e
SDK=/home/user/Doubao/chats/38413195392938277/_apk_work/tools/sdkroot
BT=$SDK/android-14
AJ=$SDK/android-34/android.jar
rm -rf build && mkdir -p build/gen build/classes build/dex

$BT/aapt2 compile --dir app/src/main/res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I $AJ --manifest app/src/main/AndroidManifest.xml \
  -R build/res.zip -A app/src/main/assets --java build/gen \
  --min-sdk-version 24 --target-sdk-version 34 \
  --version-code 1 --version-name 1.0 --auto-add-overlay

ECJ=/home/user/Doubao/chats/38413195392938277/_apk_work/tools/ecj.jar
java -jar $ECJ -source 1.8 -target 1.8 -encoding UTF-8 -nowarn -proceedOnError \
  -bootclasspath $AJ -cp $AJ -d build/classes \
  build/gen/com/myvideo/R.java app/src/main/java/com/myvideo/*.java

$BT/d8 --lib $AJ --release --min-api 24 --output build/dex $(find build/classes -name "*.class")

cd build && cp base.apk unaligned.apk && zip -q -j unaligned.apk dex/classes.dex
$BT/zipalign -f 4 unaligned.apk aligned.apk
$BT/apksigner sign --ks ../app/keystore/release.jks --ks-pass pass:light123 --key-pass pass:light123 \
  --ks-key-alias light --out ../app-release.apk aligned.apk
cd ..
ls -lh app-release.apk
