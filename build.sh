#!/bin/sh
# Builds the APK: sh build.sh [test|play]. "test" is for the emulator, the normal one for phones.
# Needs the folder android-tools beside this one (or in $ANDROID_TOOLS), the Rust libraries in $LIBS, and a signing key in $KEY and $KEYPASS.
set -e
cd "$(dirname "$0")"; . "${ANDROID_TOOLS:-../android-tools}/env.sh"
KIND=${1:-phone}; OUT=out/$KIND; J="$T/sdk/platforms/android-36/android.jar"; W() { cygpath -m "$1"; }
VERSION=${AS_VERSION:-0.3.5}; CODE=${AS_CODE:-19}
# Google Play updates its apps itself and forbids this, so "play" builds have no updater.
LIST=https://github.com/infinite667/ViewZero-Android/releases/latest/download/update.json; FILES=https://github.com/infinite667/ViewZero-Android/releases/download/; UPDATES=true; ABOUT=app/AndroidManifest.xml
[ $KIND = test ] && { LIST=${TEST_LIST:-$LIST}; FILES=${TEST_FILES:-$FILES}; }
rm -rf $OUT; mkdir -p $OUT/gen $OUT/classes $OUT/pack/lib dist
[ $KIND = play ] && { UPDATES=false; ABOUT=$OUT/AndroidManifest.xml; grep -v REQUEST_INSTALL_PACKAGES app/AndroidManifest.xml > $ABOUT; }
echo "package io.github.infinite667.viewzero; final class Made { static final boolean UPDATES = $UPDATES, TEST = $([ $KIND = test ] && echo true || echo false); static final String LIST = \"$LIST\", FILES = \"$FILES\"; }" > $OUT/gen/Made.java
aapt2 compile --dir app/res -o $OUT/res.zip
aapt2 link -o $OUT/base.apk -I "$(W $J)" --manifest $ABOUT -A app/assets --java $OUT/gen --min-sdk-version 29 --target-sdk-version 36 --version-code $CODE --version-name $VERSION $OUT/res.zip
find app/java $OUT/gen -name '*.java' > $OUT/sources
javac -nowarn -Xlint:-options -encoding UTF-8 --release 11 -classpath "$(W $J)" -d $OUT/classes @$OUT/sources
(cd $OUT/classes && jar cf ../classes.jar .)
[ $KIND = test ] && ABIS="x86_64:x86_64-linux-android" || ABIS="arm64-v8a:aarch64-linux-android armeabi-v7a:armv7-linux-androideabi"
java -Xmx1g -cp "$(W $T/sdk/build-tools/36.1.0/lib/d8.jar)" com.android.tools.r8.R8 --release --min-api 29 --lib "$(W $J)" --output $OUT/pack --pg-conf keep.pro $OUT/classes.jar
for a in $ABIS; do mkdir -p $OUT/pack/lib/${a%%:*}; cp "$LIBS/${a##*:}/release/libviewzero.so" "${TORRENT_LIBS:-torrent/target}/${a##*:}/release/libviewzero_torrent.so" $OUT/pack/lib/${a%%:*}/; done
cp $OUT/base.apk $OUT/raw.apk
# The libraries are packed, which makes the download about 6 MB smaller. Android unpacks them once.
(cd $OUT/pack && jar uf ../raw.apk classes.dex lib)
zipalign -f -P 16 4 $OUT/raw.apk $OUT/aligned.apk
java -jar "$(W $T/sdk/build-tools/36.1.0/lib/apksigner.jar)" sign --ks "$KEY" --ks-pass "file:$KEYPASS" --out dist/ViewZero-$KIND.apk $OUT/aligned.apk
rm -f dist/*.idsig; ls -l dist/ViewZero-$KIND.apk
# The two files of a release: the app itself, and what the updater reads.
if [ $KIND = phone ]; then
  mkdir -p dist/release; cp dist/ViewZero-phone.apk dist/release/ViewZero-Android.apk
  printf '{"version":"%s","size":%s,"sha256":"%s"}\n' $VERSION $(stat -c %s dist/release/ViewZero-Android.apk) $(sha256sum dist/release/ViewZero-Android.apk | cut -c1-64) > dist/release/update.json
fi
