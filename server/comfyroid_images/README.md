# Comfyroid 이미지 관리 확장

ComfyUI의 출력 및 입력 폴더에서 애셋을 조회하고 실제 파일을 변경합니다. 생성 이력은 읽거나 변경하지 않습니다.

## 설치 전 주의

삭제는 영구적입니다. 확장 자체에는 사용자 인증이나 작업별 접근 제어가 없습니다. 서버에 접근할 수 있는 사용자는 다른 사용자의 출력도 삭제하거나 이름을 변경할 수 있습니다. 신뢰하는 사용자만 접근할 수 있도록 방화벽이나 개인 VPN으로 서버를 제한하세요. 공개 서버나 모든 출처에 CORS를 허용한 서버에는 설치하지 마세요. 출력 폴더에 신뢰할 수 없는 프로세스가 쓰지 못하도록 설정하세요.

## 설치

1. 이 폴더를 통째로 복사해 `ComfyUI/custom_nodes/comfyroid_images/__init__.py`와 `management.py`가 같은 위치에 있도록 합니다.
2. ComfyUI를 다시 시작하고 `GET /comfyroid/assets?type=output`으로 파일 목록을 확인합니다. 입력 파일은 `type=input`으로 조회합니다.

## 동작

`POST /comfyroid/asset`에 JSON으로 목록의 filename, subfolder, version과 조회한 type, 삭제 시 `"delete":true`를 보냅니다. 이름 변경 시 delete 대신 `"new_name":"new.png"`를 지정합니다. 성공 시 `{"success":true}`를 반환합니다. 파일 버전이 바뀌거나 이름이 충돌하면 HTTP 409를 반환하므로 다시 조회하세요.

삭제 전 백업하세요. 워크플로우 참조, 별도 색인, 실행 캐시는 수정하지 않습니다. 입력 삭제는 환경 변수 `COMFYROID_DELETE_INPUTS=1`로 재시작한 경우에만 허용됩니다. 이전 버전의 이력 기반 변경 API는 제공하지 않습니다.

이 폴더에서 `python3 -B -m unittest discover -s tests -v`로 테스트합니다.
