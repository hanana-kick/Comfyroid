# Comfyroid APK 배포

[Release APK](https://github.com/hanana-kick/Comfyroid/actions/workflows/release-apk.yml)에서 **Run workflow**를 누르고 브랜치와 버전 태그를 지정합니다. 일반 브랜치 푸시로는 배포되지 않습니다.

- **검증**은 `publish`를 끈 기본값으로 실행합니다. 빌드, 린트, 단위 테스트 작업과 APK 정렬 검사를 실행합니다. 서명 키를 사용하거나 태그와 릴리즈를 만들지 않습니다.
- **배포**는 `publish`를 켜고 실행합니다. 새 태그는 선택한 커밋에 생성됩니다. 다른 커밋을 가리키는 태그나 기존 릴리즈는 덮어쓰지 않습니다.
- **태그 푸시**로도 바로 배포할 수 있습니다. 예를 들어 배포할 커밋에서 아래 명령을 실행합니다.

```sh
git tag v1.0.0
git push origin v1.0.0
```

[GitHub Releases](https://github.com/hanana-kick/Comfyroid/releases)에 `Comfyroid-v1.0.0.apk`와 `Comfyroid-v1.0.0.apk.sha256`이 올라갑니다. 두 파일을 같은 폴더에 받고 `shasum -a 256 -c Comfyroid-v1.0.0.apk.sha256`으로 확인할 수 있습니다.

## 최초 서명 설정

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
