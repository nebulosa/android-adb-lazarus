#!/bin/sh
# Prints the path of the SSH library's jar (JSch, the maintained fork: no dependencies, Revised
# BSD licence), downloading it once from Maven Central and checking it against the sum below.
set -eu
VERSION=2.28.9
SHA=c474d2eaebc8b7d9ff019d9bec37ede5d8d9a102ceae5fcec39b79cee0402c98
cd "$(dirname "$0")"
JAR=lib/jsch-$VERSION.jar
if [ ! -f "$JAR" ]; then
  mkdir -p lib
  curl -sSfL -o "$JAR.part" "https://repo1.maven.org/maven2/com/github/mwiede/jsch/$VERSION/jsch-$VERSION.jar"
  mv "$JAR.part" "$JAR"
fi
echo "$SHA  $JAR" | sha256sum -c - >/dev/null || { echo "jsch.sh: $JAR is not the file it should be; delete it" >&2; exit 1; }
echo "$PWD/$JAR"
