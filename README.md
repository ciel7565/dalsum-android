# 달숨 Android — dalsum-android

달숨(Dalsum) 안드로이드 앱 소스. 오프라인 명상 앱 — 로그인·광고·인터넷 연결이 없습니다.

## 1.4.0 다국어 음성

- 언어(한국어·English·日本語·简体中文·Español·Français·Deutsch·Português·Русский)를 고르면 명상 대본 문장과 안내 음성이 그 언어로 나옵니다. 음성은 기기 TTS의 해당 언어 음성을 씁니다.
- 고른 언어 음성이 기기에 없으면 다른 언어로 읽지 않고 자막으로 진행하며, 화면에 음성 내려받기 안내가 뜹니다.
- 대본 번역 꾸러미는 `web/i18n/script-<언어>.js` (원고 `tools/i18n-scripts/`, 생성 `node tools/i18n-scripts-build.mjs`).
iOS 코드는 [dalsum-ios](https://github.com/ciel7565/dalsum-ios) 리포에 있습니다.

## 버전

- 패키지: `app.dalsum`
- 버전: **1.8.2** (versionCode **12**)
- minSdk **26** (Android 8.0) · targetSdk **36**
- 권한: 알림(`POST_NOTIFICATIONS`), 포그라운드 서비스(미디어 재생), 부팅 후 재등록, 진동, 화면 깨우기. 정확한 알람 권한 없음(Play 정책). **인터넷 권한 없음.**

## 구성

| 경로 | 무엇 |
| --- | --- |
| `android/` | Android 껍데기 — `AndroidManifest.xml`, 자바 소스, 리소스, APK 빌드 스크립트(`build.sh`) |
| `web/` | 웹 화면 소스 (Preact) — `tools/build.mjs`로 `dist/www`를 만든다 |
| `tools/` | 웹 빌드·테스트·그림 계산 도구 |
| `build-dalsum-aab.sh` | AAB 빌드 스크립트 (aapt2 + bundletool, Gradle 없음) |
| `.github/workflows/android.yml` | CI — AAB 빌드 |

## 빌드

### 1. 웹 화면 만들기

```bash
npm install
node tools/build.mjs   # dist/www 생성
```

### 2. APK (테스트용)

```bash
ANDROID_JAR=$ANDROID_HOME/platforms/android-36/android.jar android/build.sh
# KEYSTORE를 지정하지 않으면 시험용 디버그 키를 새로 만들어 서명한다.
```

### 3. AAB (Play 스토어 제출용)

```bash
ANDROID_JAR=$ANDROID_HOME/platforms/android-36/android.jar \
BUNDLETOOL_JAR=/path/to/bundletool.jar \
KEYSTORE=/path/to/release.keystore KS_PASS=... KEY_ALIAS=key0 \
  ./build-dalsum-aab.sh
# 결과: build/dalsum-1.4.0.aab
```

필요 도구: JDK 17+, Android SDK (platform `android-36`, build-tools `36.0.0` — aapt2, d8, zipalign, apksigner), bundletool, Node 20+.

## 서명

서명 키스토어는 이 리포에 없습니다. 출시용 키는 본인이 준비해 `KEYSTORE` 환경 변수로 지정할 것.
달숨 Play 제출용 AAB는 `CN=Dalsum Personal Build` 키로 서명됐습니다. 키를 바꾸면 기존 설치본 업데이트가 안 되니 같은 키를 계속 쓸 것.
키스토어와 비밀번호는 절대 커밋하지 말 것.

## Play 스토어

- AAB로 제출합니다 (APK 불가). targetSdk 36.
- 신규 개인 계정은 출시 전 14일·12명 이상의 비공개 테스트가 필요합니다.
