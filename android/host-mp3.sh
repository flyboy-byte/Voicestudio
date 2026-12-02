#!/bin/sh
# Builds the MP3 library for the build machine, so Mp3Test can run it without a phone.
#   ./host-mp3.sh /some/folder && VOICEMP3_DIR=/some/folder ./gradlew testDebugUnitTest
set -eu
out="${1:?usage: host-mp3.sh <output folder>}"
here="$(cd "$(dirname "$0")/voicestudio/src/main/cpp" && pwd)"
jdk="${JAVA_HOME:?set JAVA_HOME to a JDK}"
mkdir -p "$out"
cc -shared -fPIC -O2 -w -DSTDC_HEADERS -DHAVE_LIMITS_H -DHAVE_STDINT_H -Dieee754_float32_t=float \
  -I"$jdk/include" -I"$jdk/include/linux" -I"$here/lame/include" -I"$here/lame/libmp3lame" \
  "$here/mp3.c" "$here"/lame/libmp3lame/*.c -o "$out/libvoicemp3.so" -lm
