#!/usr/bin/env bash
# Tries a city's class on this computer, without Android Studio and without a phone. It only needs a JDK (11 or later).
#
# Usage: tools/try_city/try_city.sh CLASS FROM_LAT FROM_LON TO_LAT TO_LON
# Example: tools/try_city/try_city.sh Berlin 52.5219 13.4132 52.5096 13.3759
#
# See docs/ADDING_A_CITY.md.
set -euo pipefail

if [ $# -ne 5 ]; then
  sed -n '2,/^$/s/^# \{0,1\}//p' "$0"
  exit 1
fi

HERE=$(cd "$(dirname "$0")" && pwd)
CITIES="$HERE/../../android/app/src/main/java/app/organicmaps/cities"
CACHE="${XDG_CACHE_HOME:-$HOME/.cache}/organicmaps-try-city"
JSON="${JSON_JAR:-$CACHE/json-20240303.jar}"

mkdir -p "$CACHE"
if [ ! -s "$JSON" ]; then
  # Android has this library built in.
  curl -fsSL -o "$JSON.part" https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar
  mv "$JSON.part" "$JSON"
fi

BUILD=$(mktemp -d)
trap 'rm -rf "$BUILD"' EXIT
mkdir -p "$BUILD/src/androidx/annotation" "$BUILD/classes"
for name in NonNull Nullable; do
  echo "package androidx.annotation; public @interface $name {}" > "$BUILD/src/androidx/annotation/$name.java"
done

SEPARATOR=":"
case "$(uname -s)" in MINGW* | MSYS* | CYGWIN*) SEPARATOR=";" ;; esac
javac -XDsuppressNotes -encoding UTF-8 -d "$BUILD/classes" -cp "$JSON" "$BUILD"/src/androidx/annotation/*.java "$CITIES"/*.java \
  "$HERE/TryCity.java"
java -cp "$BUILD/classes$SEPARATOR$JSON" TryCity "$@"
