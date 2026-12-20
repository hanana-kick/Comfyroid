# Comfyroid 이미지 관리 확장

ComfyUI의 생성 이력에 있는 출력 이미지의 실제 파일과 이력을 함께 수정합니다. 이미지 보기와 다운로드에는 이 확장이 필요하지 않습니다.

## 설치 전 주의

삭제는 영구적입니다. 확장 자체에는 사용자 인증이나 작업별 접근 제어가 없습니다. 서버에 접근할 수 있는 사용자는 다른 사용자의 출력도 삭제하거나 이름을 변경할 수 있습니다. 신뢰하는 사용자만 접근할 수 있도록 방화벽이나 개인 VPN으로 서버를 제한하세요. 공개 서버나 모든 출처에 CORS를 허용한 서버에는 설치하지 마세요. 출력 폴더에 신뢰할 수 없는 프로세스가 쓰지 못하도록 설정하세요.

## 설치

1. 이 폴더를 통째로 복사해 `ComfyUI/custom_nodes/comfyroid_images/__init__.py`와 `management.py`가 같은 위치에 있도록 합니다.
2. ComfyUI를 다시 시작합니다. `GET /comfyroid/capabilities`의 응답이 `image_management`와 `asset_management`를 모두 `true`로 표시하는지 확인합니다.

## 동작

`POST /comfyroid/image`에 `Content-Type: application/json`으로 다음과 같이 요청합니다.

```json
{
  "prompt_id": "실제 생성 작업 ID",
  "image": {"filename": "old.png", "subfolder": "", "type": "output"},
  "new_name": "new.png"
}
```

- 확장자를 유지한 새 파일명을 지정합니다. 삭제하려면 `new_name`에 명시적으로 `null`을 보냅니다. 성공 시 HTTP 200과 `{"success":true}`, 이름 충돌 시 HTTP 409를 반환합니다.
- 지정한 작업의 `outputs` 아래 배열에 등록된 이미지, 오디오, 영상, 3D, 텍스트 파일만 처리합니다. 같은 파일을 참조하는 다른 작업의 이미지 목록도 갱신하며, 남은 출력이 없는 작업만 이력에서 제거합니다. 이름 변경은 이미지만 지원합니다. 이 경로에서는 입력 파일, 임시 미리보기, 심볼릭 링크는 처리하지 않습니다.
- ComfyUI의 메모리 내 생성 이력에만 연동합니다. 별도 Assets 색인과 실행 캐시는 갱신하지 않습니다. POSIX 시스템에서 이름을 변경하려면 출력 파일 시스템이 하드 링크를 지원해야 합니다.

이 폴더에서 `python3 -B -m unittest discover -s tests -v`를 실행하면 임시 폴더와 가상 이력으로 테스트할 수 있습니다.

## 입력 파일 삭제

기본값은 비활성입니다. 신뢰할 수 있는 서버에서만 환경 변수 `COMFYROID_DELETE_INPUTS=1`을 지정해 재시작하면 서버에 접근 가능한 모든 사용자가 입력 파일을 영구 삭제할 수 있습니다. 워크플로우의 파일 참조는 자동 복구되지 않습니다. `POST /comfyroid/input/delete`는 JSON 본문에 `type` 값 `input`, `filename`, `subfolder`, `delete` 값 `true`를 받습니다.
