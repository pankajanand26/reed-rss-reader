#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-$ANDROID_SDK/build-tools/35.0.0}"
PLATFORM_JAR="${ANDROID_PLATFORM_JAR:-$ANDROID_SDK/platforms/android-35/android.jar}"
OUT_DIR="$PROJECT_DIR/build"

if [[ ! -d "$BUILD_TOOLS" ]]; then
  echo "ERROR: Android build-tools not found at $BUILD_TOOLS" >&2
  exit 1
fi
if [[ ! -f "$PLATFORM_JAR" ]]; then
  echo "ERROR: Android platform jar not found at $PLATFORM_JAR" >&2
  exit 1
fi

VERSION_NAME="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$PROJECT_DIR/AndroidManifest.xml" | head -n 1)"
VERSION_CODE="$(sed -n 's/.*android:versionCode="\([^"]*\)".*/\1/p' "$PROJECT_DIR/AndroidManifest.xml" | head -n 1)"
VERSION_NAME="${VERSION_NAME:-1.0.0}"
VERSION_CODE="${VERSION_CODE:-1}"

APK_NAME="${APK_NAME:-Reed-RSS-Reader-v${VERSION_NAME}.apk}"
KEYSTORE="${KEYSTORE_PATH:-$PROJECT_DIR/reed-release.jks}"
STORE_PASS="${KEYSTORE_PASS:-reedrss2026}"
KEY_PASS="${KEY_PASS:-$STORE_PASS}"
KEY_ALIAS="${KEY_ALIAS:-reedkey}"

rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR/compiled_res" "$OUT_DIR/gen" "$OUT_DIR/classes" "$OUT_DIR/dex"

echo "Building Reed v${VERSION_NAME} (code ${VERSION_CODE})..."

echo "1/6 Compiling Android resources with aapt2..."
"$BUILD_TOOLS/aapt2" compile --dir "$PROJECT_DIR/res" -o "$OUT_DIR/compiled_res.zip"

echo "2/6 Linking resources and assets into base APK..."
"$BUILD_TOOLS/aapt2" link \
  -o "$OUT_DIR/base.apk" \
  -I "$PLATFORM_JAR" \
  --manifest "$PROJECT_DIR/AndroidManifest.xml" \
  --java "$OUT_DIR/gen" \
  -A "$PROJECT_DIR/assets" \
  --auto-add-overlay \
  "$OUT_DIR/compiled_res.zip"

echo "3/6 Compiling Java sources..."
mapfile -t JAVA_FILES < <(find "$PROJECT_DIR/src" "$OUT_DIR/gen" -name "*.java")
javac --release 11 \
  -classpath "$PLATFORM_JAR" \
  -d "$OUT_DIR/classes" \
  "${JAVA_FILES[@]}"

echo "4/6 Converting bytecode to DEX with d8..."
mapfile -t CLASS_FILES < <(find "$OUT_DIR/classes" -name "*.class")
"$BUILD_TOOLS/d8" \
  --min-api 24 \
  --lib "$PLATFORM_JAR" \
  --output "$OUT_DIR/dex" \
  "${CLASS_FILES[@]}"

echo "5/6 Packaging classes.dex and aligning APK..."
cp "$OUT_DIR/base.apk" "$OUT_DIR/unaligned.apk"
(
  cd "$OUT_DIR/dex"
  python3 -c "
import zipfile
with zipfile.ZipFile('$OUT_DIR/unaligned.apk', 'a', zipfile.ZIP_DEFLATED) as z:
    z.write('classes.dex', 'classes.dex')
"
)
"$BUILD_TOOLS/zipalign" -f -p 4 "$OUT_DIR/unaligned.apk" "$OUT_DIR/aligned.apk"

echo "6/6 Signing APK (v1 + v2 + v3)..."
if [[ ! -f "$KEYSTORE" ]]; then
  echo "Keystore not found at $KEYSTORE; generating a new keystore..."
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass "$STORE_PASS" \
    -keypass "$KEY_PASS" \
    -alias "$KEY_ALIAS" \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=Reed RSS, O=Reed, C=US" \
    >/dev/null 2>&1
fi

FINAL_APK="$PROJECT_DIR/$APK_NAME"
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass "pass:$STORE_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --ks-key-alias "$KEY_ALIAS" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$FINAL_APK" \
  "$OUT_DIR/aligned.apk"

echo "--- Verifying signature ---"
"$BUILD_TOOLS/apksigner" verify --verbose "$FINAL_APK"
echo "--- APK info ---"
BADGING="$("$BUILD_TOOLS/aapt2" dump badging "$FINAL_APK")"
printf '%s\n' "$BADGING" | head -n 15
ls -lh "$FINAL_APK"
