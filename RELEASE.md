# Comfyroid 배포

[Release Comfyroid](https://github.com/hanana-kick/Comfyroid/actions/workflows/release.yml)에서 **Run workflow**를 누르고 브랜치와 버전 태그를 지정합니다. 일반 브랜치 푸시로는 배포되지 않습니다.

- **검증**은 `publish`를 끈 기본값으로 실행합니다. 빌드, 린트, 단위 테스트 작업과 APK 정렬 검사를 실행합니다. 서명 키를 사용하거나 태그와 릴리즈를 만들지 않습니다.
- **배포**는 `publish`를 켜고 실행합니다. 새 태그는 선택한 커밋에 생성됩니다. 다른 커밋을 가리키는 태그나 기존 릴리즈는 덮어쓰지 않습니다.
- **태그 푸시**로도 바로 배포할 수 있습니다. 예를 들어 배포할 커밋에서 아래 명령을 실행합니다.

```sh
git tag v1.0.0
git push origin v1.0.0
```

[GitHub Releases](https://github.com/hanana-kick/Comfyroid/releases)에 `Comfyroid-v1.0.0.apk`와 `Comfyroid-v1.0.0.apk.sha256`이 올라갑니다. 두 파일을 같은 폴더에 받고 `shasum -a 256 -c Comfyroid-v1.0.0.apk.sha256`으로 확인할 수 있습니다.

## macOS 및 통합 빌드

- 기존 태그 푸시는 Android APK와 체크섬만 배포합니다.
- 통합 빌드는 수동 실행에서 `include_macos`를 켭니다. Android와 Apple Silicon·Intel용 macOS 빌드가 같은 버전으로 실행됩니다. `publish`까지 켜면 각 파일과 SHA-256 체크섬을 한 릴리즈에 게시합니다. 선택한 작업이 실패하면 게시하지 않습니다.
- [Build macOS](https://github.com/hanana-kick/Comfyroid/actions/workflows/release-macos.yml)를 단독 실행하면 테스트와 DMG 생성 후 Actions 아티팩트만 남깁니다.

현재 macOS 자동 빌드는 임시 서명(ad hoc)을 사용하며 Apple 공증을 받지 않았습니다. 외부에서 받은 파일은 Gatekeeper가 실행을 제한할 수 있습니다. 개발자 배포용으로 전환하려면 Developer ID Application 서명과 공증 절차를 추가하세요. Android 서명 키는 macOS 작업에 전달되지 않습니다.

### 로컬 macOS 패키징

Xcode의 Swift 6 도구와 macOS SDK가 있는 Mac에서 실행합니다. 기본값은 현재 Mac의 아키텍처입니다. 키체인의 서명 ID를 사용하려면 `MAC_SIGN_IDENTITY`를 설정하세요.

```sh
./desktop/package.sh 1.3.0
open desktop/build/Comfyroid.app
```

두 아키텍처를 각각 빌드할 때는 다음과 같이 출력 경로를 분리합니다.

```sh
for arch in arm64 x86_64; do
  ARCH="$arch" OUT_DIR="$PWD/desktop/build/$arch" ./desktop/package.sh 1.3.0
done
```

## Android 최초 서명 설정

배포에 사용할 Android 키스토어를 저장소 밖에 보관하고, [Actions secrets](https://github.com/hanana-kick/Comfyroid/settings/secrets/actions)에 아래 값을 등록합니다. 서명 키가 없거나 서명 검증이 실패하면 게시가 중단됩니다.

| 시크릿 | 값 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | JKS 또는 PKCS12 키스토어 파일의 Base64 문자열 |
| `ANDROID_KEYSTORE_PASSWORD` | 키스토어 비밀번호 |
| `ANDROID_KEY_ALIAS` | 서명할 키의 별칭 |
| `ANDROID_KEY_PASSWORD` | 키 비밀번호가 키스토어 비밀번호와 다를 때만 등록 |

이미 배포한 앱은 같은 서명 키를 사용합니다. 최초 배포 시 사용할 키가 없다면 JDK의 `keytool`로 한 번만 생성합니다. 아래 예시는 이 저장소의 루트에서 실행합니다. 비밀번호는 프롬프트에 입력하고 키스토어와 함께 안전하게 백업합니다.

```sh
umask 077
mkdir -p "$HOME/.android"
keytool -genkeypair -keystore "$HOME/.android/comfyroid-release.p12" \
  -storetype PKCS12 -alias comfyroid -keyalg RSA -keysize 3072 -validity 10000 \
  -dname "CN=Comfyroid"
base64 < "$HOME/.android/comfyroid-release.p12" | tr -d '\n' | gh secret set ANDROID_KEYSTORE_BASE64
printf %s comfyroid | gh secret set ANDROID_KEY_ALIAS
gh secret set ANDROID_KEYSTORE_PASSWORD
```

## 버전 규칙

태그 형식은 `vMAJOR.MINOR.PATCH`입니다. 각 숫자는 0부터 999까지이며 앞에 불필요한 0을 붙이지 않습니다. `v0.0.1`부터 사용할 수 있습니다.

`v1.2.3`은 Android의 `versionName`이 `1.2.3`이고 `versionCode`는 `1002003`입니다. `major × 1,000,000 + minor × 1,000 + patch`로 계산하므로 업데이트할 때마다 이전보다 높은 버전을 사용하세요. 로컬 기본 빌드의 버전은 그대로 유지됩니다.
