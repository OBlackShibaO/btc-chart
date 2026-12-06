#!/bin/sh
# Builds the widget app without Gradle, using the Android SDK on this Mac.
# Output: android/build/PriceWidget.apk (signed with the local debug key, for your own phone)
# Raise --version-code and --version-name below for each release.
set -eu
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-36/android.jar"
KEY="$HOME/.android/debug.keystore"
OUT=build

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/assets"
cp ../index.html ../thai-stocks.json "$OUT/assets/"   # the chart screen shows the same page as the web

"$BT/aapt2" compile --dir res -o "$OUT/res/res.zip"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$JAR" \
    --manifest AndroidManifest.xml --java "$OUT/gen" -A "$OUT/assets" \
    --min-sdk-version 26 --target-sdk-version 36 --version-code 3 --version-name 1.2 \
    "$OUT/res/res.zip"

javac --release 11 -nowarn -encoding UTF-8 -cp "$JAR" -d "$OUT/classes" \
    $(find src "$OUT/gen" -name '*.java')
"$BT/d8" --release --min-api 26 --lib "$JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

cp "$OUT/dex/classes.dex" "$OUT/classes.dex"
(cd "$OUT" && zip -q -j unsigned.apk classes.dex)
"$BT/zipalign" -p -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KEY" --ks-pass pass:android --key-pass pass:android \
    --ks-key-alias androiddebugkey --out "$OUT/PriceWidget.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$OUT/PriceWidget.apk"
echo "built $(pwd)/$OUT/PriceWidget.apk ($(du -h "$OUT/PriceWidget.apk" | cut -f1))"
