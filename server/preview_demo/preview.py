"""Loopback-only preview fixture. Run with python3 -B preview.py."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import base64
import hashlib
import json
import mimetypes
import os
from pathlib import Path
import re
import shutil
import sys
import threading
import time
from urllib.parse import parse_qs, urlsplit

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "comfyroid_images"))
from management import ImageError, asset_listing, delete_all, manage_asset, open_song, transfer_asset

ROOT = HERE / "output"
ROOTS = {"output": ROOT, "input": HERE / "input", "archive": HERE / "comfyroid_archive"}
LOCK = threading.Lock()


def seed():
    ROOTS["archive"].mkdir(exist_ok=True)
    if not ROOTS["input"].exists():
        ROOTS["input"].mkdir()
        shutil.copyfile(HERE / "samples/orbit.mp3", ROOTS["input"] / "imported.mp3")
    if ROOT.exists():
        return
    ROOT.mkdir()
    for i, name in enumerate(("cover.png", "orbit.mp3", "demo.mp4", "demo.obj", "notes.txt", "tone.wav")):
        path = shutil.copyfile(HERE / "samples" / name, ROOT / name)
        stamp = time.time() - i
        os.utime(path, (stamp, stamp))


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def reply(self, value, status=200):
        self.send_data(json.dumps(value).encode(), "application/json", status)

    def send_data(self, data, mime, status, interval=None):
        self.send_response(status)
        if interval:
            self.send_header("Content-Range", interval)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Accept-Ranges", "bytes")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(data)

    def live(self):
        # The demo has no queued jobs. Only handle Android's ping and close frames.
        key = self.headers.get("Sec-WebSocket-Key")
        if not key or self.headers.get("Upgrade", "").lower() != "websocket":
            return self.send_error(400)
        challenge = (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").encode()
        self.send_response(101)
        self.send_header("Upgrade", "websocket")
        self.send_header("Connection", "Upgrade")
        self.send_header("Sec-WebSocket-Accept", base64.b64encode(hashlib.sha1(challenge).digest()).decode())
        self.end_headers()
        self.close_connection = True
        self.connection.settimeout(60)
        while True:
            header = self.rfile.read(2)
            if len(header) != 2 or header[0] not in (0x88, 0x89) or not 128 <= header[1] <= 253:
                return
            length = header[1] - 128
            data = self.rfile.read(4 + length)
            if len(data) != 4 + length:
                return
            payload = bytes(b ^ data[i % 4] for i, b in enumerate(data[4:]))
            closing = header[0] == 0x88
            self.wfile.write(bytes([0x88 if closing else 0x8A, length]) + payload)
            if closing:
                return

    def do_GET(self):
        url = urlsplit(self.path)
        query = dict((k, v[0]) for k, v in parse_qs(url.query).items())
        if url.path in ("/comfyroid/assets", "/view", "/comfyroid/archive", "/comfyroid/song"):
            kind = query.get("type")
            if kind not in ROOTS:
                return self.send_error(400)
            name = query.get("filename")
            folder = query.get("subfolder", "")
            with LOCK:
                listing = asset_listing(ROOTS[kind], kind)
                if url.path == "/comfyroid/assets":
                    return self.reply(dict(listing, can_remove=True))
                if url.path != "/comfyroid/song" and (url.path == "/comfyroid/archive") != (kind == "archive"):
                    return self.send_error(400)
                if (folder, name) not in {(f["subfolder"], f["filename"]) for f in listing["files"]}:
                    return self.send_error(404)
                if url.path == "/comfyroid/song":
                    try:
                        raw, audio, size = open_song(ROOTS[kind], query)
                        with raw, audio:
                            if size > 32 * 1024 * 1024:
                                return self.send_error(413)
                            data = audio.read()
                        name = "mix.flac"
                    except ImageError as exc:
                        return self.send_error(exc.status)
                else:
                    data = (ROOTS[kind] / folder / name).read_bytes()
            mime = mimetypes.guess_type(name)[0] or "application/octet-stream"
            match = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
            if not match:
                return self.send_data(data, mime, 200)
            start = int(match[1])
            end = min(len(data) - 1, int(match[2] or len(data)))
            if start > end:
                return self.send_error(416)
            return self.send_data(data[start:end + 1], mime, 206, f"bytes {start}-{end}/{len(data)}")
        if url.path == "/ws":
            return self.live()
        self.reply([] if url.path == "/v2/userdata" else {})

    do_HEAD = do_GET

    def do_POST(self):
        if self.path not in ("/comfyroid/asset", "/comfyroid/transfer", "/comfyroid/delete-all") or self.headers.get_content_type() != "application/json":
            return self.send_error(400)
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 8192:
                return self.send_error(400)
            body = json.loads(self.rfile.read(length))
            if not isinstance(body, dict) or body.get("type") not in ("input", "output", "archive"):
                return self.send_error(400)
            with LOCK:
                if self.path == "/comfyroid/transfer":
                    return self.reply({"success": True, "file": transfer_asset(ROOTS, body)})
                if self.path == "/comfyroid/delete-all":
                    return self.reply({"success": True, "deleted": delete_all(ROOTS, body)})
                manage_asset(ROOTS[body["type"]], body)
        except ValueError:
            return self.send_error(400)
        except ImageError as exc:
            return self.send_error(exc.status)
        except FileExistsError:
            return self.send_error(409)
        except FileNotFoundError:
            return self.send_error(404)
        self.reply({"success": True})


if __name__ == "__main__":
    seed()
    ThreadingHTTPServer(("127.0.0.1", 18468), Handler).serve_forever()
