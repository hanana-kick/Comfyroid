# PreviewDemo

Android 및 macOS 미리보기 사용자 테스트용 로컬 서버입니다. 이미지, 앨범 커버가 있는 MP3, 영상, OBJ, 텍스트, 파형용 WAV를 제공합니다. 맥에서는 기기 연결 없이 `http://127.0.0.1:18468`로 접속하세요.

Orbit 데모 앱 플로우를 편집하고 실행하면 서버가 모의 작업 ID를 반환합니다. 편집 내용과 큐는 메모리에만 저장되며 서버를 다시 시작하면 초기화됩니다. 실제 생성 작업은 수행하지 않습니다.

프로젝트 루트에서 실행합니다.

```sh
python3 -B server/preview_demo/preview.py
```

기기가 연결된 상태에서 다른 터미널로 `adb reverse tcp:18468 tcp:18468`을 실행합니다. 앱에 `http://127.0.0.1:18468`을 등록한 뒤 애셋의 생성됨 탭을 엽니다. ADB 연결이 끊어지면 재연결 후 위 포트 연결 명령을 다시 실행하세요.

처음 실행하면 `samples`의 복사본이 생성됨(`output`)과 가져옴(`input`)에 나타납니다. 미리보기에서 보관하면 `comfyroid_archive`로 이동합니다. 두 탭의 전체 삭제를 테스트해도 보관 파일과 `samples` 원본은 유지됩니다. 변경은 재시작해도 유지됩니다. 초기화하려면 서버를 중지하고 세 폴더를 다른 이름으로 옮긴 뒤 다시 실행하세요. 이 폴더에 개인 파일을 두지 마세요.

macOS에서 `com.comfyroid.preview`라는 이름으로 실행한 백그라운드 데모는 `launchctl remove com.comfyroid.preview`로 중지할 수 있습니다. 기기의 포트 연결은 `adb reverse --remove tcp:18468`로 해제합니다.

테스트할 ZIP 형식의 `.song` 파일을 `output`에 넣으면 앱에서 내부 FLAC을 재생할 수 있습니다. 데모 서버는 FLAC 크기를 32 MiB로 제한합니다.
