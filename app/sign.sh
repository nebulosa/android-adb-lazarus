#!/bin/sh
# sign.sh BUILD: signs build/BUILD/aligned.apk into build/adb-lazarus-BUILD.apk. build.sh calls it, inside the
# same image. Both builds take the same key, so one installs over the other.
#
# With nothing mounted at /key the key is signing.ks, made here on the first build and kept out of
# git. Keep that file: a later build signed with the same key installs as an update and keeps the
# granted permissions, while a build signed with another can only replace the app after an uninstall.
#
# release.sh mounts a key of yours that lives elsewhere: /key/keystore, /key/passwords (a Java
# properties file with storePassword and keyPassword) and its alias in $KEY_ALIAS.
set -eu
APK=build/adb-lazarus-$1.apk IN=build/$1/aligned.apk
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
if [ -f /key/keystore ]; then
  password() { # the value of one property; a properties file may escape characters, which is not undone here
    sed -n "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*//p" /key/passwords | tr -d '\r' | tail -n1
  }
  STORE_PASSWORD=$(password storePassword) KEY_PASSWORD=$(password keyPassword)
  case "$STORE_PASSWORD$KEY_PASSWORD" in *\\*) echo "sign.sh: a password with a backslash is not supported" >&2; exit 1 ;; esac
  [ -n "$STORE_PASSWORD" ] && [ -n "$KEY_PASSWORD" ] || { echo "sign.sh: storePassword or keyPassword is missing" >&2; exit 1; }
  export STORE_PASSWORD KEY_PASSWORD # apksigner reads them from here: an argument would be seen by `ps`
  set -- --ks /key/keystore --ks-key-alias "$KEY_ALIAS" --ks-pass env:STORE_PASSWORD --key-pass env:KEY_PASSWORD
else
  [ -f signing.ks ] || keytool -genkeypair -keystore signing.ks -storepass android -keypass android \
    -alias lazarus -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=adb-lazarus" >/dev/null
  set -- --ks signing.ks --ks-pass pass:android --key-pass pass:android
fi
# Scheme v1 is for Android 6 and older, and it writes the key's alias into the APK as a file name.
"$BT/apksigner" sign "$@" --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false --out "$APK" "$IN"
"$BT/apksigner" verify --print-certs "$APK" | head -2
"$BT/aapt2" dump badging "$APK" | grep -E "^(package|launchable-activity|uses-permission)"
ls -l "$APK"
