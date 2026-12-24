#!/bin/sh
# The APKs e2e/emulator.sh installs, all with the key build.sh makes for itself: both builds as they are, in
# app/build/, and the same code under the higher numbers its `update` part asks for, in app/build/next/. From app/:
#   docker run --rm -v "$PWD":/app -v "$PWD/../e2e":/e2e:ro -w /app ghcr.io/cirruslabs/android-sdk:36 sh /e2e/next.sh
set -eu
rm -rf build/next && mkdir -p build/next
for one in full-2 core-3 full-4 core-5 full-6; do
  VERSION_CODE=${one#*-} sh build.sh "${one%-*}" >/dev/null 2>&1
  mv "build/adb-lazarus-${one%-*}.apk" "build/next/$one.apk"
done
sh build.sh core; sh build.sh full
