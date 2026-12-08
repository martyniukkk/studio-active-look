#!/bin/sh
set -eu

STUDIO_APP="${STUDIO_APP:-/Applications/Android Studio.app}"
JDK="$STUDIO_APP/Contents/jbr/Contents/Home/bin"
LIB="$STUDIO_APP/Contents/lib"
OUT="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)/build"
VERSION=1.0.0

if [ ! -x "$JDK/javac" ]; then
  echo "Android Studio JBR was not found at $JDK" >&2
  exit 1
fi
case "$(cat "$STUDIO_APP/Contents/Resources/build.txt")" in
  AI-261.*|AI-262.*) ;;
  *) echo "Unsupported Android Studio build: $(cat "$STUDIO_APP/Contents/Resources/build.txt") (expected 261.* or 262.*)" >&2; exit 1 ;;
esac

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
