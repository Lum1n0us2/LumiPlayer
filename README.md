# LumiPlayer

기기에 저장된 동영상을 찾아 재생하는 안드로이드 앱입니다. Android 8.0(API 26) 이상과 최신 Android System WebView를 권장합니다.

[설치용 APK와 버전별 변경 사항](https://github.com/Lum1n0us2/LumiPlayer/releases)

## 사용법

Android System WebView 105 미만이거나 렌더링 프로세스가 종료되면 간단한 목록과 기본 재생 컨트롤을 사용합니다. 이 모드에서는 동영상 조회, 파일 열기와 재생을 지원합니다. 아래는 최신 WebView 기준의 사용법입니다.

- 첫 화면에서 **동영상 접근 허용**을 누르면 미디어 저장소에 등록된 동영상이 표시됩니다. Android 14 이상에서는 일부 동영상만 허용할 수 있습니다. 오른쪽 위 **+**로 한 파일씩 열 수도 있습니다.
- 폴더 탭은 동영상을 폴더 이름으로 묶어 보여 줍니다. 같은 이름의 폴더는 함께 표시됩니다. 파일 옆의 더보기 메뉴에서 즐겨찾기를 추가하거나 파일 정보를 확인하세요.
- 영상을 누르면 저장된 위치부터 재생됩니다. 재생 화면을 탭하면 조작 버튼이 나타납니다. 속도 버튼을 누르면 0.5배부터 2배까지 순환합니다. 뒤로 가면 목록으로 돌아갑니다.
- 설정에서 화면 모드를 고르고 이어보기 기록을 지울 수 있습니다. 원본 영상은 변경하지 않습니다.

## 구조와 권한

Java로 구현한 앱이 MediaStore와 시스템 문서 선택기를 통해 동영상에 접근합니다. 재생에는 Android VideoView와 MediaPlayer를 사용하며 코덱 지원 범위는 기기에 따라 달라집니다. 앱의 로컬 HTML, CSS, JavaScript 화면은 WebView에서 실행됩니다. 외부 페이지 이동을 차단하고 인터넷 권한을 요청하지 않습니다. 즐겨찾기와 재생 위치는 앱 내부에 저장합니다.

Android 12L 이하는 READ_EXTERNAL_STORAGE, Android 13 이상은 READ_MEDIA_VIDEO를 사용합니다. Android 14 이상에서는 READ_MEDIA_VISUAL_USER_SELECTED도 요청합니다.

## 개발

JDK 17, Android SDK 플랫폼 35와 Build Tools 35.0.0을 설치하고 ANDROID_HOME을 지정합니다. Android Studio에서 이 폴더를 열거나 아래 명령을 실행하세요.

```sh
./gradlew lintDebug assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

디버그 키와 릴리즈 키가 다르면 같은 기기에 덮어 설치할 수 없습니다. 기존 앱 삭제 시 저장한 설정과 재생 기록도 지워집니다.

브라우저에서 공용 UI를 확인하려면 `python3 -m http.server 3000 --directory web`을 실행하고 로컬 주소를 여세요. 브라우저에서는 직접 선택한 파일만 현재 탭에서 사용할 수 있습니다. Python Playwright, Chromium, FFmpeg를 설치한 환경에서 `python3 tests/library.py`로 MP4 재생과 파일 목록 동작을 검사할 수 있습니다.

## 프리릴리즈

저장소의 Actions secrets에 KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD를 설정합니다. 버전에 맞는 v 태그를 푸시하면 GitHub Actions가 APK를 빌드하고 서명과 버전을 검증한 뒤 APK와 SHA-256 체크섬을 프리릴리즈로 게시합니다. 키 파일과 비밀번호는 저장소에 넣지 마세요.

아이콘은 [Lucide](https://lucide.dev/)를 사용했습니다. [라이선스](web/LICENSE-lucide.txt)
