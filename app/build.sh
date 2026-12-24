#!/bin/sh
# Builds one of the two apps with the SDK's own tools (no Gradle) into build/adb-lazarus-BUILD.apk:
#   core   keeps wireless debugging on, for a phone on your own network; no permission to use the network
#   full   the same, and remote access through an SSH relay, for a phone somewhere else
# Run it inside an Android SDK image, with the whole repo there, from this folder:
#   docker run --rm -v "$PWD/..":/repo -w /repo/app ghcr.io/cirruslabs/android-sdk:36 sh build.sh core
#   docker run --rm -v "$PWD/..":/repo -w /repo/app ghcr.io/cirruslabs/android-sdk:36 sh build.sh full
# With a second argument, `unsigned`, it stops before signing.
# The app's versionCode is the number in VERSION, one more in each release, and its versionName is the commit it
# was built from: `git rev-parse --short=7 HEAD`, with -dirty after it when a tracked file differs, or `unknown`
# where git has no answer. COMMIT in the environment says it instead, for a copy of the tree without its .git.
# VERSION_CODE in the environment goes before VERSION: a build that goes back to older code must still carry a
# higher number.
# TEST_ID=another.package.name gives a copy that installs beside the real one.
set -eu
BUILD=${1:-}
case $BUILD in core|full) ;; *) sed -n '2,/^set/s/^# \{0,1\}//p' "$0" >&2; exit 2 ;; esac
CODE=${VERSION_CODE:-$(cat VERSION)}
[ -n "${COMMIT:-}" ] || COMMIT=$(sh commit.sh)
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
PLAT=$(ls -d "$ANDROID_HOME"/platforms/android-* | sort -V | tail -1)
OUT=build/$BUILD
echo "$BUILD $CODE, commit $COMMIT · build-tools: $BT · platform: $PLAT"
rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex"
if [ "$BUILD" = full ]; then
  JSCH=$(sh jsch.sh)
  cp AndroidManifest.xml "$OUT/AndroidManifest.xml"
else
  JSCH=""
  sed '/<!-- full -->/,/<!-- \/full -->/d' AndroidManifest.xml > "$OUT/AndroidManifest.xml"
fi
# shellcheck disable=SC2046 # no path here holds a blank
javac -source 11 -target 11 -Xlint:-options -classpath "$PLAT/android.jar${JSCH:+:$JSCH}" -d "$OUT/classes" \
  $(find src "$BUILD" -name '*.java')
# R8 is d8 with a shrinker: what neither the app nor $BUILD/keep.pro reaches stays out. No name is changed.
# shellcheck disable=SC2046
java -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 --release --min-api 34 --lib "$PLAT/android.jar" \
  --pg-conf keep.pro $([ ! -f "$BUILD/keep.pro" ] || echo --pg-conf "$BUILD/keep.pro") \
  --output "$OUT/dex" $JSCH $(find "$OUT/classes" -name '*.class')
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link --manifest "$OUT/AndroidManifest.xml" -I "$PLAT/android.jar" --min-sdk-version 34 \
  --target-sdk-version 35 --version-code "$CODE" --version-name "$COMMIT" \
  ${TEST_ID:+--rename-manifest-package "$TEST_ID"} -o "$OUT/unsigned.apk" "$OUT/res.zip"
(cd "$OUT/dex" && "$BT/aapt" add ../unsigned.apk classes.dex >/dev/null)
if [ "$BUILD" = full ]; then # the library's licences travel with it
  (cd "$OUT" && jar xf "$JSCH" META-INF/LICENSE.txt META-INF/LICENSE.JZlib.txt META-INF/LICENSE.jBCrypt.txt \
    && mv META-INF assets && "$BT/aapt" add unsigned.apk assets/* >/dev/null)
fi
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
[ "${2:-}" = unsigned ] || sh sign.sh "$BUILD"
