# LumiPlayer

기기에 저장된 동영상을 찾아 재생하는 안드로이드 앱입니다. Android 8.0(API 26) 이상과 최신 Android System WebView를 권장합니다.

[설치용 APK와 버전별 변경 사항](https://github.com/Lum1n0us2/LumiPlayer/releases)

## 사용법

처음 앱을 열면 Android가 동영상 접근 권한을 요청합니다. 전체 접근을 허용하면 기기 미디어 저장소에 등록된 동영상이 자동으로 표시됩니다. Android 14 이상에서 일부만 허용했다면 **권한 변경**으로 범위를 조정할 수 있습니다. Android가 색인하지 않은 파일이나 다른 앱의 비공개 저장소는 기본 자동 목록에 포함되지 않습니다.

- 첫 화면이나 폴더 안에서 **수정일 ↓** 등 현재 정렬 기준을 누르면 **보기 및 정렬**이 열립니다. 기준과 방향을 선택한 뒤 **적용**을 누르세요. 목록과 격자를 전환하거나 **표시 항목**에서 썸네일, 확장자, 재생 시간, 해상도 등 표시할 정보를 정할 수 있습니다.
- **폴더** 탭은 경로별로 분리된 폴더를 보여 줍니다. **계층별**은 상위 폴더부터 열고, **한눈에**는 동영상이 있는 폴더를 한 번에 봅니다. 폴더별 크기와 길이는 포함된 동영상의 합계로 계산합니다.
- 첫 탭은 **폴더**, 다음 탭은 **동영상**입니다. 동영상 탭에서 전체 파일을 볼 수 있습니다. **새로고침**을 누르면 목록을 다시 읽습니다.
- 폴더나 동영상을 길게 눌러 한 항목을 선택하세요. 화면 하단에 **이름 변경**과 **삭제**가 나타납니다. 뒤로 가거나 선택한 항목을 다시 누르면 선택이 해제됩니다. 동영상의 확장자는 자동으로 유지됩니다.
- 폴더를 변경할 때는 Android 선택기에서 화면에 표시된 폴더와 같은 폴더를 선택하세요. 다른 경로를 선택하면 작업을 중단합니다. 저장소 루트, 가상 폴더, Android가 보호하는 일부 폴더는 변경할 수 없습니다. **폴더를 삭제하면 하위 폴더와 영상 외 파일도 함께 삭제되며 되돌릴 수 없습니다.**
- 영상을 누르면 저장된 위치부터 재생됩니다. 재생 화면을 탭하면 조작 버튼이 나타납니다. 속도 버튼을 누르면 0.5배부터 2배까지 순환합니다. 뒤로 가면 목록으로 돌아갑니다.
- 파일 옆의 더보기 메뉴에서 즐겨찾기와 파일 정보를 확인할 수 있습니다. 설정은 별도 화면에서 열립니다.
- **설정 → 일반 → 테마**에서 시스템 설정, 라이트, 다크 중 하나를 고를 수 있습니다. **사용 기록 삭제**는 재생 위치, 재생 기록과 검색 내용을 지웁니다. **설정 초기화**는 테마, 목록 필터, 보기 및 정렬을 기본값으로 되돌립니다. 두 기능 모두 즐겨찾기와 실제 파일을 유지합니다. **버전 기록**에는 앱 버전이 표시됩니다.
- **설정 → 목록**에서 **.nomedia 인식**과 **숨겨진 파일 표시**를 따로 설정합니다. 기본값은 각각 켜짐과 꺼짐입니다. 현재 폴더나 상위 폴더의 `.nomedia` 파일이 확인되면 해당 폴더 아래의 영상이 제외됩니다. 점으로 시작하는 파일이나 숨겨진 폴더 안의 영상을 보려면 숨겨진 파일 표시를 켜세요. 두 조건에 모두 해당하면 .nomedia 인식도 꺼야 합니다.
- Android가 색인하지 않은 영상을 보려면 숨겨진 파일 표시를 켜거나 .nomedia 인식을 끈 다음 **폴더 연결**에서 로컬 폴더를 지정하세요. 상위 폴더까지 확인하려면 그 폴더를 연결하세요. Android가 읽기를 허용한 범위에서만 표시됩니다. 연결 해제는 폴더와 파일을 삭제하지 않습니다.

첫 프레임률 조회에는 시간이 걸릴 수 있습니다. 값이 없는 영상은 정렬 방향에 관계없이 끝에 표시합니다. Android System WebView가 없거나 105 미만인 경우 또는 렌더링 프로세스 종료 시에는 폴더 탐색, 파일 관리, 정렬, 설정과 재생을 지원하는 기본 목록으로 전환합니다.

## 구조와 권한

Java로 구현한 앱이 MediaStore와 시스템 문서 선택기를 통해 동영상에 접근합니다. 재생에는 Android VideoView와 MediaPlayer를 사용하며 코덱 지원 범위는 기기에 따라 달라집니다. 앱의 로컬 HTML, CSS, JavaScript 화면은 WebView에서 실행됩니다. 외부 페이지 이동을 차단하고 인터넷 권한을 요청하지 않습니다. 즐겨찾기와 재생 위치는 앱 내부에 저장합니다.

Android 12L 이하는 READ_EXTERNAL_STORAGE, Android 13 이상은 READ_MEDIA_VIDEO를 사용합니다. Android 14 이상에서는 READ_MEDIA_VISUAL_USER_SELECTED도 요청합니다. Android 9 이하에서 파일을 변경할 때만 WRITE_EXTERNAL_STORAGE 권한을 추가로 요청합니다. Android 10 이상에서는 시스템 승인 절차를 따릅니다. 폴더 이름 변경과 삭제에는 작업할 폴더를 매번 직접 확인합니다. 목록에서 명시적으로 연결한 폴더만 읽기 권한을 저장하며 **해제**를 누르면 해당 권한을 반환합니다.

## 개발

JDK 21, Android SDK 플랫폼 35와 Build Tools 35.0.0을 설치하고 ANDROID_HOME을 지정합니다. Android Studio에서 이 폴더를 열거나 아래 명령을 실행하세요.

```sh
./gradlew lintDebug assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

디버그 키와 릴리즈 키가 다르면 같은 기기에 덮어 설치할 수 없습니다. 기존 앱 삭제 시 저장한 설정과 재생 기록도 지워집니다.

브라우저에서 공용 UI를 확인하려면 `python3 -m http.server 3000 --directory web`을 실행하고 로컬 주소를 여세요. 브라우저에서 이름 변경과 삭제는 현재 탭의 미리보기에만 적용됩니다. 실제 파일 변경은 Android 앱에서만 할 수 있습니다. Python Playwright, Chromium, FFmpeg를 설치한 환경에서 `python3 tests/library.py`로 MP4 재생과 파일 목록 동작을, `python3 tests/sorting.py`로 정렬과 표시 설정, 폴더 탐색, 제한된 접근 상태의 UI를 검사할 수 있습니다. `python3 tests/management.py`는 길게 누르기, 이름 변경, 삭제, 설정과 기록 관리를 검사합니다. `python3 tests/settings.py`는 설정 이동, 테마 선택과 두 필터의 조합을 확인합니다.

디버그 빌드 후 폴더 권한 검사와 실제 임시 파일을 사용한 목록 필터 검사를 실행할 수 있습니다.

```sh
classes="app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes:$ANDROID_HOME/platforms/android-35/android.jar"
javac -cp "$classes" -d build/checks tests/FolderChecks.java tests/ListFilterChecks.java
java -ea -cp "build/checks:$classes" kr.lumi.player.FolderChecks
java -ea -cp "build/checks:$classes" kr.lumi.player.ListFilterChecks
```

## 프리릴리즈

저장소의 Actions secrets에 KEYSTORE_BASE64, KEYSTORE_PASSWORD, KEY_ALIAS, KEY_PASSWORD를 설정합니다. 버전에 맞는 v 태그를 푸시하면 GitHub Actions가 APK를 빌드하고 서명과 버전을 검증한 뒤 APK와 SHA-256 체크섬을 프리릴리즈로 게시합니다. 키 파일과 비밀번호는 저장소에 넣지 마세요.

아이콘은 [Lucide](https://lucide.dev/)를 사용했습니다. [라이선스](web/LICENSE-lucide.txt)
