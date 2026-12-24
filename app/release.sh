#!/usr/bin/env bash
# Makes the files of a release, both builds signed with a key of yours that is kept somewhere else and read
# where it is. Run on the host: bash app/release.sh
# In dist/: adb-lazarus-core.apk, adb-lazarus-full.apk and SHA256SUMS.
# Commit first, with app/VERSION one higher than in the release before: the APKs carry that number and the commit,
# and nothing is signed that was not built from the commit checked out here.
# With the argument `built` it only signs what `build.sh core unsigned` and `build.sh full unsigned` left in
# build/, made on another machine, say: the key never leaves this one. build.sh alone makes a key of its own,
# for a copy nobody else installs.
#
# ${XDG_CONFIG_HOME:-~/.config}/adb-lazarus/signing.conf, readable by you alone, says where:
#   KEYSTORE=/path/to/the.keystore
#   ALIAS=its-alias
#   PASSWORDS=/path/to/a.properties     with storePassword= and keyPassword=
#   LINEAGE=…                           accepted, not used
set -euo pipefail
cd "$(dirname "$0")"
IMAGE=ghcr.io/cirruslabs/android-sdk:36
conf=${XDG_CONFIG_HOME:-$HOME/.config}/adb-lazarus/signing.conf
die() { echo "release.sh: $*" >&2; exit 1; }
[ -f "$conf" ] || die "no $conf (the top of this script says what goes in it)"
[ "$(stat -c %a "$conf")" = 600 ] || die "$conf must be mode 600"
KEYSTORE="" ALIAS="" PASSWORDS=""
while IFS= read -r line || [ -n "$line" ]; do
  case $line in
    ''|'#'*) ;;
    LINEAGE=*) ;;
    KEYSTORE=*|ALIAS=*|PASSWORDS=*) printf -v "${line%%=*}" '%s' "${line#*=}" ;;
    *) die "$conf: unknown line: ${line%%=*}" ;;
  esac
done < "$conf"
[ -n "$ALIAS" ] || die "$conf: ALIAS is missing"
[ -f "$KEYSTORE" ] && [ -f "$PASSWORDS" ] || die "$conf: KEYSTORE or PASSWORDS is not a file"
keys=(-v "$KEYSTORE:/key/keystore:ro" -v "$PASSWORDS:/key/passwords:ro" -e "KEY_ALIAS=$ALIAS")
# Two steps: what downloads and compiles never sees the key, and what sees the key has no network.
VERSION=$(cat VERSION) COMMIT=$(sh commit.sh)
case $COMMIT in unknown|*-dirty) die "the commit is $COMMIT: a release is built from a clean commit" ;; esac
rm -rf dist; mkdir dist
for build in core full; do
  [ "${1:-}" = built ] || docker run --rm --cpus 2 -e "COMMIT=$COMMIT" -v "$PWD:/app" -w /app "$IMAGE" sh build.sh $build unsigned
  nice docker run --rm --cpus 1 --network none -v "$PWD:/app" -w /app "${keys[@]}" "$IMAGE" sh sign.sh $build
  carried=$(docker run --rm --cpus 1 --network none -v "$PWD:/app:ro" -w /app "$IMAGE" sh -c \
    '"$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)/aapt2" dump badging "$1" | head -n 1' _ "build/adb-lazarus-$build.apk")
  [[ $carried == *" versionCode='$VERSION' versionName='$COMMIT' "* ]] || die "$build is not $VERSION from $COMMIT: $carried"
  cp "build/adb-lazarus-$build.apk" "dist/adb-lazarus-$build.apk"
done
(cd dist && sha256sum -- *.apk > SHA256SUMS && cat SHA256SUMS && ls -l)
