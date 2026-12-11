#!/usr/bin/env bash
# 달숨 AAB 빌드 (Gradle 없이 aapt2 + bundletool)
# 원본 build.sh의 APK 파이프라인을 --proto-format으로 바꿔 AAB 모듈을 만든다.
#
# 쓰는 법:
#   node tools/build.mjs                                  # 먼저 웹 화면을 dist/www 에 만든다
#   ANDROID_JAR=$ANDROID_HOME/platforms/android-36/android.jar \
#   BUNDLETOOL_JAR=/path/to/bundletool.jar \
#   KEYSTORE=/path/to/release.keystore KS_PASS=... KEY_ALIAS=key0 \
#     ./build-dalsum-aab.sh [결과 AAB 경로]
#
#   ANDROID_JAR, BUNDLETOOL_JAR가 없으면 $ANDROID_HOME 아래에서 찾는다.
#   KEYSTORE를 지정하지 않으면 결과 폴더에 시험용 디버그 키를 새로 만들어 서명한다.
#   (스토어 제출용이 아니다 — 출시용 키는 본인이 준비해 KEYSTORE로 지정할 것.)
#   서명 키스토어는 이 리포에 없다. 키스토어와 비밀번호는 절대 커밋하지 말 것.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
SRC="$ROOT"
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:--Djava.io.tmpdir=$ROOT/build/tmp}"
AJ="${ANDROID_JAR:?ANDROID_JAR 에 android-36/android.jar 경로를 넣어 주세요 (예: \$ANDROID_HOME/platforms/android-36/android.jar)}"
BUNDLETOOL="${BUNDLETOOL_JAR:?BUNDLETOOL_JAR 에 bundletool.jar 경로를 넣어 주세요}"
BT="${ANDROID_BUILD_TOOLS:-}"
[ -n "$BT" ] && export PATH="$BT:$PATH"
for t in aapt2 javac d8 zipalign apksigner jarsigner zip unzip java; do
  command -v "$t" >/dev/null || { echo "필요한 도구가 없습니다: $t" >&2; exit 1; }
done
[ -f "$BUNDLETOOL" ] || { echo "bundletool.jar 가 없습니다: $BUNDLETOOL" >&2; exit 1; }
[ -f "$SRC/dist/www/index.html" ] || { echo "dist/www 가 없습니다. 먼저 'node tools/build.mjs' 를 실행하세요." >&2; exit 1; }

OUT="${OUT_DIR:-$ROOT/build/aab-$(date +%Y%m%d-%H%M%S)}"
AAB_OUT="${1:-$ROOT/build/dalsum-1.2.0.aab}"
[ -e "$OUT" ] && { echo "OUT exists: $OUT (다른 이름을 주세요)" >&2; exit 1; }
mkdir -p "$OUT/gen" "$OUT/cls" "$OUT/dex" "$OUT/assets" "$OUT/stage" "$(dirname "$AAB_OUT")"
cp -r "$SRC/dist/www" "$OUT/assets/www"
cp -r "$SRC/android" "$OUT/android-src"
# 리포의 매니페스트는 이미 targetSdk 36이다. 혹시 34가 남아 있으면 올린다.
sed -i 's/android:targetSdkVersion="34"/android:targetSdkVersion="36"/' "$OUT/android-src/AndroidManifest.xml" || true
grep -o 'targetSdkVersion="[0-9]*"' "$OUT/android-src/AndroidManifest.xml"

KS="${KEYSTORE:-}"
KS_PASS="${KS_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-key0}"
if [ -z "$KS" ]; then
  KS="$OUT/debug.keystore"
  echo "!! KEYSTORE 미지정 — 시험용 디버그 키를 새로 만듭니다 (스토어 제출용 아님)"
  keytool -genkeypair -keystore "$KS" -storepass "$KS_PASS" -keypass "$KS_PASS" -alias "$KEY_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Dalsum Debug, O=Dalsum, C=KR" >/dev/null 2>&1
fi

echo "== 1. aapt2 compile+link (proto-format) =="
aapt2 compile --dir "$OUT/android-src/res" -o "$OUT/res.zip"
aapt2 link --proto-format -o "$OUT/base.apk" -I "$AJ" --manifest "$OUT/android-src/AndroidManifest.xml" \
  --java "$OUT/gen" -A "$OUT/assets" "$OUT/res.zip"

echo "== 2. javac =="
# shellcheck disable=SC2046
javac -nowarn -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJ" -classpath "$AJ" -d "$OUT/cls" \
  $(find "$OUT/gen" "$OUT/android-src/src" -name '*.java') 2>&1 | grep -v -e JAVA_TOOL_OPTIONS -e '^warning: \[options\]' -e '^[0-9]* warning' || true
[ -f "$OUT/cls/app/dalsum/MainActivity.class" ] || { echo "javac failed" >&2; exit 1; }

echo "== 3. d8 =="
# shellcheck disable=SC2046
d8 --release --min-api 26 --lib "$AJ" --output "$OUT/dex" $(find "$OUT/cls" -name '*.class')
[ -f "$OUT/dex/classes.dex" ] || { echo "d8 failed" >&2; exit 1; }
(cd "$OUT/dex" && zip -q -j ../base.apk classes.dex)

echo "== 4. zipalign =="
zipalign -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"

echo "== 5. AAB module assembly =="
rm -rf "$OUT/module" "$OUT/module-tmp" && mkdir -p "$OUT/module/manifest" "$OUT/module/dex"
unzip -q -o "$OUT/aligned.apk" -d "$OUT/module-tmp"
mv "$OUT/module-tmp/AndroidManifest.xml" "$OUT/module/manifest/AndroidManifest.xml"
mv "$OUT/module-tmp/classes.dex" "$OUT/module/dex/classes.dex"
mv "$OUT/module-tmp/resources.pb" "$OUT/module/resources.pb"
mv "$OUT/module-tmp/res" "$OUT/module/res"
mv "$OUT/module-tmp/assets" "$OUT/module/assets"
(cd "$OUT/module" && zip -q -r ../base.zip .)
cat > "$OUT/BundleConfig.json" <<'EOF'
{"compression":{"uncompressedGlob":["**/*.so"]}}
EOF
java -jar "$BUNDLETOOL" build-bundle \
  --modules="$OUT/base.zip" --config="$OUT/BundleConfig.json" --output="$OUT/dalsum.aab"

echo "== 6. sign AAB =="
apksigner sign --min-sdk-version 26 --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" --ks-key-alias "$KEY_ALIAS" \
  --out "$AAB_OUT" "$OUT/dalsum.aab"

echo "== 7. verify =="
# NOTE: apksigner verify는 AAB에 쓸 수 없다. jarsigner + bundletool validate로 확인한다.
jarsigner -verify "$AAB_OUT" 2>&1 | grep -v JAVA_TOOL_OPTIONS
keytool -printcert -jarfile "$AAB_OUT" 2>&1 | grep -E "Owner:|SHA256:"
java -jar "$BUNDLETOOL" validate --bundle="$AAB_OUT"
ls -la "$AAB_OUT"
