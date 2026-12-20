# PreviewDemo

안드로이드 미리보기 사용자 테스트용 로컬 서버입니다. 이미지, 앨범 커버가 있는 MP3, 영상, OBJ, 텍스트, 파형용 WAV를 제공합니다. 실제 워크플로우 실행은 지원하지 않습니다.

프로젝트 루트에서 실행합니다.

```sh
python3 -B server/preview_demo/preview.py
```

기기가 연결된 상태에서 다른 터미널로 `adb reverse tcp:18468 tcp:18468`을 실행합니다. 앱에 `http://127.0.0.1:18468`을 등록한 뒤 애셋의 생성됨 탭을 엽니다. ADB 연결이 끊어지면 재연결 후 위 포트 연결 명령을 다시 실행하세요.

서버는 최초 실행 시 samples를 output에 복사합니다. 삭제와 이름 변경은 output 파일에 실제로 적용되고 재시작해도 유지됩니다. 샘플을 초기화하려면 서버 종료 후 output 폴더를 다른 이름으로 옮기고 서버를 다시 실행하세요. 이 폴더에 개인 파일을 두지 마세요.

macOS에서 `com.comfyroid.preview`라는 이름으로 실행한 백그라운드 데모는 `launchctl remove com.comfyroid.preview`로 중지할 수 있습니다. 기기의 포트 연결은 `adb reverse --remove tcp:18468`로 해제합니다.
