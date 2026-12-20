# Comfyroid

ComfyUI 서버에 연결하는 Android 및 macOS 클라이언트입니다. Android는 Kotlin과 Jetpack Compose, macOS는 SwiftUI와 AppKit, AVKit을 사용합니다. 맥 앱은 Swift로 컴파일되며 JDK나 Android SDK가 필요하지 않습니다.

| 경로 | 역할 |
| --- | --- |
| `app/` | Android 화면, 서버 저장소, 업로드·다운로드와 미디어 처리 |
| `shared/model/` | Kotlin 서버·그래프·큐 모델 |
| `shared/workflow/` | 워크플로우 파싱, 서브그래프, 입력 해석, 실행 프롬프트 |
| `shared/assets/` | Kotlin 애셋 조회, 분류와 미리보기·원본 URL 생성 |
| `shared/core/` | Kotlin ComfyUI 클라이언트, WebSocket, 앱 플로우 저장소 |
| `shared/ui/` | Android Compose 테마와 화면 구성 요소 |
| `shared/contracts/` | Kotlin과 Swift가 동일하게 해석해야 하는 워크플로우와 애셋 예제 |
| `desktop/` | Xcode에서 열 수 있는 Swift 패키지와 macOS 앱 패키징 |
| `server/` | [서버 확장](https://github.com/hanana-kick/ComfyUI-Comfyroid) 사본과 [PreviewDemo](server/preview_demo/README.md) |

두 앱은 같은 서버의 [앱 플로우 형식](APP_FLOW.md)과 애셋 API를 사용합니다. Swift 클라이언트는 Kotlin 모듈과 독립적으로 구현됩니다. 프로토콜을 바꿀 때는 공통 샘플과 양쪽 테스트를 함께 갱신하세요.

## Android

Android Studio에서 저장소 루트를 열거나 Android SDK 37.2와 JDK 21 이상을 설정한 뒤 실행합니다.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :shared:core:test :app:lintDebug
```

## macOS

macOS 14 이상과 Swift 6을 지원하는 Xcode를 사용합니다. Xcode에서 `desktop/Package.swift`를 열고 Comfyroid를 실행하거나 저장소 루트에서 다음 명령을 사용하세요.

```sh
swift test --package-path desktop
swift run --package-path desktop Comfyroid
```

첫 실행 때 서버 주소를 입력합니다. 데모 서버가 실행 중이면 `http://127.0.0.1:18468`을 사용할 수 있습니다. 서버 추가는 ⌘K, 새로고침은 ⌘R입니다. 최근 서버 주소는 이 Mac에 저장됩니다.

서버 플로우에서 워크플로우를 선택해 앱 플로우로 추가할 수 있습니다. 편집(⌘E)에서 입력 라벨, 기본값, 순서, 섹션과 표시 여부를 지정하세요. 서버에 저장(⌘S)하면 Android와 공유하는 워크플로우의 `extra.comfyroid.appFlow`가 갱신됩니다. 실행 화면에서 바꾼 값은 해당 요청에만 적용됩니다. 실행(⌘Return) 후 실행 큐에서 접수된 작업을 확인하세요.

맥의 HanaMusicAlbum 입력에서 **곡 선택**과 **커버 선택**을 열면 생성됨·가져옴·보관을 검색할 수 있습니다. 수록곡은 .song 파일을 여러 개 선택하고 위아래 버튼으로 순서를 바꿉니다. 커버는 PNG, JPG, JPEG, WebP 중 하나를 선택합니다. 앨범 노드가 직접 읽을 수 없는 위치의 파일은 선택 확정 시 원본을 유지하고 서버의 ComfyroidAlbums 폴더에 복사합니다. 확장에 `/comfyroid/album-asset`이 없으면 맥을 경유하며 99 MiB를 초과하는 파일 복사에는 확장 업데이트가 필요합니다. 격리된 복사 테스트는 `python3 -B desktop/test-album.py`로 실행합니다.

**앨범 생성 후 원본 곡 자동 보관**은 기본으로 켜져 있습니다. 완성본은 생성됨에 남고 선택한 원본 곡은 보관의 앨범명 폴더로 이동합니다. 보관에 있던 곡도 함께 정리합니다. 원본을 옮기지 않으려면 실행 전에 스위치를 끄세요. 자동 보관에는 ComfyroidAlbum 노드가 포함된 [서버 확장](server/comfyroid_images/README.md)이 필요합니다.

애셋 목록에는 서버 확장이 필요합니다. 이미지와 영상은 확대할 수 있고 음악은 앨범 커버가 있으면 함께 표시합니다. `.song` 재생에는 확장 v1.2.0 이상의 FLAC 경로를 사용합니다. 원본 저장은 `.song` 전체를 내려받습니다. 텍스트는 최대 2 MiB까지 표시합니다. OBJ 등 지원되는 모델은 드래그로 회전하고 시점을 초기화할 수 있습니다. 미디어와 모델 지원 범위는 macOS 디코더와 SceneKit, Model I/O에 따릅니다. [로컬 데모](server/preview_demo/README.md)에서 실제 생성 없이 편집과 실행 요청을 시험할 수 있습니다.

로컬 데모가 실행 중일 때 `COMFYROID_DEMO=1 swift test --package-path desktop`으로 읽기 전용 연결 테스트를 포함할 수 있습니다. 패키징과 배포는 [릴리즈 안내](RELEASE.md)를 참조하세요.

Android와 macOS에서 `.song`을 열면 가사를 스크롤하고 커버와 전환할 수 있습니다. 가사 조회에는 이 저장소의 `/comfyroid/song/lyrics`를 지원하는 서버 확장 설치와 재시작이 필요합니다. 가사가 없거나 조회할 수 없으면 기존 미리보기를 유지합니다.

### Mac 파일 관리

도구 막대의 관리 메뉴와 항목의 보조 클릭 메뉴를 사용합니다. 앱 플로우에서 JSON 가져오기는 앱 등록을 포함합니다. 서버 플로우에서는 원본 JSON을 올립니다. 이동은 워크플로우 루트 기준의 경로를 입력합니다. 여러 파일은 ⌘ 클릭으로 선택합니다. 앱 등록 해제는 화면 설정만 지우며 서버 플로우의 삭제는 원본을 지웁니다.

애셋 메모는 이 Mac에 저장됩니다. 서버가 허용하면 보관·복원·삭제할 수 있고 생성됨과 보관에서는 이름을 바꿀 수 있습니다. 생성됨·가져옴의 전체 삭제는 검색을 비운 상태에서만 가능하며 하위 폴더를 포함합니다.

서버 메뉴에서 이름·주소·사진을 바꾸고 애셋 목록에서 종류를 필터링할 수 있습니다. 워크플로우 상단의 노드 연결 버튼으로 입력·출력 노드를 따라가며 실행 값을 바꿉니다. 미디어 입력의 파일 선택에서 서버의 가져옴 목록과 일치하는 파일을 미리 볼 수 있습니다. 실행 큐는 WebSocket으로 노드 진행률을 받고 주기적으로 작업 목록을 다시 조회합니다.
