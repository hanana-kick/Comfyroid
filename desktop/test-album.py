"""Run asset selection tests against isolated temporary storage on loopback."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
from zipfile import ZipFile

desktop = Path(__file__).resolve().parent
sys.path.insert(0, str(desktop.parent / "server/preview_demo"))
import preview

with tempfile.TemporaryDirectory() as tmp:
    for kind in preview.ROOTS:
        folder = Path(tmp) / kind
        preview.ROOTS[kind] = folder
        if kind == "archive":
            folder = folder / "output"
        folder.mkdir(parents=True)
        for ext in ("song", "png"):
            (folder / ("한 글 +." + ext)).write_bytes(b"asset")
    with ZipFile(preview.ROOTS["output"] / "테스트 +.song", "w") as package:
        package.writestr("lyrics.txt", "첫 줄\n둘째 줄")
    with preview.ThreadingHTTPServer(("127.0.0.1", 0), preview.Handler) as server:
        threading.Thread(target=server.serve_forever, daemon=True).start()
        env = dict(os.environ, COMFYROID_ALBUM_FIXTURE=str(server.server_port))
        sys.exit(subprocess.call(["swift", "test"], cwd=desktop, env=env))
