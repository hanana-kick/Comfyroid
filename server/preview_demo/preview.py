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
from urllib.parse import parse_qs, urlsplit, unquote

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "comfyroid_images"))
from management import ImageError, album_asset, asset_listing, delete_all, manage_asset, open_song, song_lyrics, transfer_asset

ROOT = HERE / "output"
ROOTS = {"output": ROOT, "input": HERE / "input", "archive": HERE / "comfyroid_archive"}
LOCK = threading.Lock()

# A local, in-memory fixture. No requests are forwarded to a real ComfyUI server.
FLOW_PATH = "/userdata/workflows/Orbit.json"
SCHEMA = {
    "title": ["STRING", {}], "lyrics": ["STRING", {"multiline": True}],
    "style": [["Acoustic", "Electronic", "Jazz", "Ambient"], {}],
    "bpm": ["INT", {"min": 40, "max": 240}], "instrumental": ["BOOLEAN", {}],
}
FLOW = {
    "nodes": [{"id": 1, "type": "PreviewSong", "title": "곡 정보",
               "inputs": [{"name": key, "type": "COMBO" if key == "style" else spec[0],
                           "widget": {"name": key}, "link": None} for key, spec in SCHEMA.items()],
               "widgets_values": ["Orbit", "", "Ambient", 96, False]}],
    "links": [],
    "extra": {"comfyroid": {"appFlow": {"version": 1, "name": "Orbit · 데모",
        "sections": [{"title": "곡 정보", "fields": [
            {"nodeId": "1", "input": "title", "label": "곡 제목"},
            {"nodeId": "1", "input": "lyrics", "label": "가사"}]},
            {"title": "사운드", "fields": [
            {"nodeId": "1", "input": "style", "label": "스타일"},
            {"nodeId": "1", "input": "bpm", "label": "템포 (BPM)"},
            {"nodeId": "1", "input": "instrumental", "label": "연주곡"}]}]}}},
}
JOBS = []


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
        if url.path == "/v2/userdata":
            return self.reply([{"type": "file", "name": "Orbit.json"}] if query.get("path") == "workflows" else [])
        if unquote(url.path) == FLOW_PATH:
            with LOCK:
                return self.reply(FLOW)
        if url.path == "/object_info/PreviewSong":
            return self.reply({"PreviewSong": {"input": {"required": SCHEMA},
                               "input_order": {"required": list(SCHEMA)}, "output_node": True}})
        if url.path == "/queue":
            with LOCK:
                return self.reply({"queue_running": [], "queue_pending": JOBS})
        if url.path in ("/comfyroid/assets", "/view", "/comfyroid/archive", "/comfyroid/song", "/comfyroid/song/lyrics"):
            kind = query.get("type")
            if kind not in ROOTS:
                return self.send_error(400)
            name = query.get("filename")
            folder = query.get("subfolder", "")
            with LOCK:
                listing = asset_listing(ROOTS[kind], kind)
                if url.path == "/comfyroid/assets":
                    return self.reply(dict(listing, can_remove=True))
                if url.path == "/comfyroid/song/lyrics":
                    try:
                        return self.send_data(song_lyrics(ROOTS[kind], query).encode(), "text/plain; charset=utf-8", 200)
                    except ImageError as exc:
                        return self.send_error(exc.status)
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
        url = urlsplit(self.path)
        if unquote(url.path) in (FLOW_PATH, "/prompt"):
            if self.headers.get_content_type() != "application/json":
                return self.send_error(415)
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if not 0 < size <= 1024 * 1024:
                    return self.send_error(413)
                data = json.loads(self.rfile.read(size))
                with LOCK:
                    if url.path == "/prompt":
                        node = data["prompt"]["1"]
                        if node["class_type"] != "PreviewSong" or set(node["inputs"]) != set(SCHEMA):
                            return self.send_error(400)
                        number = JOBS[-1][0] + 1 if JOBS else 1
                        receipt = f"demo-{number}"
                        JOBS.append([number, receipt, {}])
                        del JOBS[:-20]
                        return self.reply({"prompt_id": receipt, "node_errors": {}})
                    if data["nodes"] != FLOW["nodes"] or data["links"] != FLOW["links"]:
                        return self.send_error(409)
                    FLOW["extra"]["comfyroid"]["appFlow"] = data["extra"]["comfyroid"]["appFlow"]
                    return self.reply("workflows/Orbit.json")
            except (KeyError, TypeError, ValueError):
                return self.send_error(400)
        if self.path not in ("/comfyroid/album-asset", "/comfyroid/asset", "/comfyroid/transfer", "/comfyroid/delete-all") or self.headers.get_content_type() != "application/json":
            return self.send_error(400)
        try:
            length = int(self.headers.get("Content-Length", "0"))
            if not 0 < length <= 8192:
                return self.send_error(400)
            body = json.loads(self.rfile.read(length))
            if not isinstance(body, dict) or body.get("type") not in ("input", "output", "archive"):
                return self.send_error(400)
            with LOCK:
                if self.path == "/comfyroid/album-asset":
                    return self.reply(album_asset(ROOTS, body))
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
