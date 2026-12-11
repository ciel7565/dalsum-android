#!/usr/bin/env bash
# 달숨 Android APK를 Gradle 없이 만든다.
#   aapt2(리소스 묶기) → javac(자바 컴파일) → d8 또는 dalvik-exchange(안드로이드용 바이트코드로 변환)
#   → zipalign(정렬) → apksigner(서명)
#
# 쓰는 법:
#   node tools/build.mjs                      # 먼저 웹 화면을 dist/www 에 만든다
#   ANDROID_JAR=/path/to/android-34.jar android/build.sh [결과폴더]
#
# 환경 변수:
#   ANDROID_JAR   Android SDK의 platforms/android-34/android.jar (필수)
#   KEYSTORE      서명에 쓸 키 저장소. 없으면 결과 폴더 옆에 디버그용 키를 새로 만든다.
#   KS_PASS       키 저장소 암호 (기본 android)
#   KEY_ALIAS     키 이름 (기본 key0)
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(dirname "$HERE")"
AJ="${ANDROID_JAR:?ANDROID_JAR 에 android.jar 경로를 넣어 주세요}"
WWW="$ROOT/dist/www"
OUT="${1:-$ROOT/build/android-$(date +%Y%m%d-%H%M%S)}"
KS_PASS="${KS_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-key0}"

[ -f "$AJ" ] || { echo "android.jar 가 없습니다: $AJ" >&2; exit 1; }
[ -f "$WWW/index.html" ] || { echo "dist/www 가 없습니다. 먼저 'node tools/build.mjs' 를 실행하세요." >&2; exit 1; }
[ -e "$OUT" ] && { echo "결과 폴더가 이미 있습니다: $OUT (다른 이름을 주세요)" >&2; exit 1; }
for t in aapt2 javac zipalign apksigner zip; do
  command -v "$t" >/dev/null || { echo "필요한 도구가 없습니다: $t" >&2; exit 1; }
done

mkdir -p "$OUT/gen" "$OUT/cls" "$OUT/dex" "$OUT/assets"
cp -r "$WWW" "$OUT/assets/www"

echo "① 리소스 묶기"
aapt2 compile --dir "$HERE/res" -o "$OUT/res.zip"
aapt2 link -o "$OUT/base.apk" -I "$AJ" --manifest "$HERE/AndroidManifest.xml" \
  --java "$OUT/gen" -A "$OUT/assets" "$OUT/res.zip"

echo "② 자바 컴파일"
# shellcheck disable=SC2046
javac -nowarn -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJ" -classpath "$AJ" -d "$OUT/cls" \
  $(find "$OUT/gen" "$HERE/src" -name '*.java') 2>&1 | grep -v -e JAVA_TOOL_OPTIONS -e '^warning: \[options\]' -e '^[0-9]* warning' || true
[ -f "$OUT/cls/app/dalsum/MainActivity.class" ] || { echo "컴파일에 실패했습니다" >&2; exit 1; }

echo "③ 안드로이드 바이트코드로 변환"
if command -v d8 >/dev/null; then
  # shellcheck disable=SC2046
  d8 --release --min-api 26 --lib "$AJ" --output "$OUT/dex" $(find "$OUT/cls" -name '*.class')
else
  dalvik-exchange --dex --min-sdk-version=26 --output="$OUT/dex/classes.dex" "$OUT/cls" 2>&1 | grep -v JAVA_TOOL_OPTIONS || true
fi
[ -f "$OUT/dex/classes.dex" ] || { echo "변환에 실패했습니다" >&2; exit 1; }
(cd "$OUT/dex" && zip -q -j ../base.apk classes.dex)

echo "④ 정렬·서명"
zipalign -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"
KS="${KEYSTORE:-}"
if [ -z "$KS" ]; then
  KS="$OUT/debug.keystore"
  keytool -genkeypair -keystore "$KS" -storepass "$KS_PASS" -keypass "$KS_PASS" -alias "$KEY_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Dalsum Debug, O=Dalsum, C=KR" >/dev/null 2>&1
fi
apksigner sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" --ks-key-alias "$KEY_ALIAS" \
  --out "$OUT/dalsum.apk" "$OUT/aligned.apk" 2>&1 | grep -v JAVA_TOOL_OPTIONS || true
apksigner verify "$OUT/dalsum.apk" 2>&1 | grep -v JAVA_TOOL_OPTIONS || true
echo "완성: $OUT/dalsum.apk ($(du -h "$OUT/dalsum.apk" | cut -f1))"
