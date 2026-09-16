#!/bin/sh
set -eu

STUDIO_APP="${STUDIO_APP:-/Applications/Android Studio.app}"
JDK="$STUDIO_APP/Contents/jbr/Contents/Home/bin"
LIB="$STUDIO_APP/Contents/lib"
OUT="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)/build"
VERSION=1.0.0
TARGET_BUILD=AI-261.26222.65.2614.16204760

if [ ! -x "$JDK/javac" ]; then
  echo "Android Studio JBR was not found at $JDK" >&2
  exit 1
fi
if [ "$(cat "$STUDIO_APP/Contents/Resources/build.txt")" != "$TARGET_BUILD" ]; then
  echo "This build is intended for Android Studio $TARGET_BUILD" >&2
  exit 1
fi

rm -rf "$OUT/classes" "$OUT/package"
mkdir -p "$OUT/classes" "$OUT/package/KeepAndroidStudioVisuallyActive/lib" "$OUT/distributions"
"$JDK/javac" --release 21 -cp "$LIB/*" -d "$OUT/classes" \
  src/main/java/dev/vitalii/keepactive/*.java
cp -R src/main/resources/. "$OUT/classes/"
"$JDK/jar" --create --file "$OUT/package/KeepAndroidStudioVisuallyActive/lib/KeepAndroidStudioVisuallyActive.jar" \
  -C "$OUT/classes" .
rm -f "$OUT/distributions/StudioActiveLook-$VERSION.zip"
(
  cd "$OUT/package"
  /usr/bin/zip -qr "$OUT/distributions/StudioActiveLook-$VERSION.zip" KeepAndroidStudioVisuallyActive
)
echo "$OUT/distributions/StudioActiveLook-$VERSION.zip"
