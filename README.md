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

맥 초기 버전은 앱 플로우와 서버 폴더 탐색, 노드 및 연결 수 확인, 큐 조회, 생성됨·가져옴·보관 목록 검색, 이미지·음악·영상 미리보기를 제공합니다. 애셋 목록에는 서버 확장이 필요합니다. `.song`은 확장 v1.2.0 이상의 FLAC 경로를 사용합니다. 재생에 필요한 임시 음원은 미리보기를 닫을 때 정리합니다. 미디어 지원 범위는 macOS 디코더에 따릅니다. 워크플로우 실행·편집, 애셋 변경, 전용 3D 뷰어는 현재 Android 앱에서 사용할 수 있습니다.

로컬 데모가 실행 중일 때 `COMFYROID_DEMO=1 swift test --package-path desktop`으로 읽기 전용 연결 테스트를 포함할 수 있습니다. 패키징과 배포는 [릴리즈 안내](RELEASE.md)를 참조하세요.
