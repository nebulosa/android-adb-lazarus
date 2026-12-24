#!/bin/sh
# The unit tests of both builds: no phone, no network. Run it where a JDK is, from this folder:
#   docker run --rm --cpus 2 -v "$PWD":/app -w /app ghcr.io/cirruslabs/android-sdk:36 sh test.sh
# Android's jar is not on the classpath, so the tunnel package cannot come to depend on it. The
# library's classes for newer Java versions are off, because Android does not load them either.
set -eu
cd "$(dirname "$0")"
JSCH=$(sh jsch.sh)
OUT=build/test-classes
rm -rf "$OUT" && mkdir -p "$OUT"
javac -source 11 -target 11 -Xlint:all,-options -Werror -cp "$JSCH" -d "$OUT" src/io/nebulosa/adblazarus/Asks.java src/io/nebulosa/adblazarus/Soon.java \
  src/io/nebulosa/adblazarus/Rejoin.java src/io/nebulosa/adblazarus/StayOn.java $(find full/io/nebulosa/adblazarus/tunnel test -name '*.java')
[ "${1:-}" = compile ] || java -Djdk.util.jar.enableMultiRelease=false -cp "$OUT:$JSCH" \
  io.nebulosa.adblazarus.tunnel.UnitTests
