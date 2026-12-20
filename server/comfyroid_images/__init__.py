"""Optional file operations for trusted ComfyUI servers."""

import asyncio
import logging
import os
import threading
from functools import wraps

from aiohttp import web
import folder_paths
from server import PromptServer

from .management import (ImageError, album_asset, archive_path, asset_listing, check_roots,
                         delete_all, inputs_enabled, manage_asset, open_song, song_lyrics, transfer_asset)

NODE_CLASS_MAPPINGS = {}
routes = PromptServer.instance.routes
storage_lock = threading.Lock()
ALLOW_INPUT_REMOVAL = inputs_enabled(os.path.dirname(__file__))


def storage_roots():
    roots = {
        "input": folder_paths.get_input_directory(),
        "output": folder_paths.get_output_directory(),
        "archive": os.path.join(folder_paths.base_path, "comfyroid_archive"),
    }
    check_roots(roots)
    return roots


def storage_operation(fn=None, *, copies_only=False):
    if fn is None:
        return lambda handler: storage_operation(handler, copies_only=copies_only)

    @wraps(fn)
    async def handle(request):
        if request.method == "POST":
            if request.content_type != "application/json":
                return web.json_response({"error": "Expected JSON"}, status=415)
            try:
                body = await request.json()
            except ValueError:
                return web.json_response({"error": "Invalid JSON"}, status=400)
            if not isinstance(body, dict):
                return web.json_response({"error": "Expected object"}, status=400)
        else:
            body = dict(request.query)

        def run():
            # Keep operations serialized even if the requesting client disconnects.
            with storage_lock:
                roots = storage_roots()
                kind = body.get("type")
                if kind not in ("input", "output", "archive"):
                    raise ImageError(400, "Invalid asset type")
                if kind == "archive" or body.get("action") == "archive":
                    os.makedirs(roots["archive"], exist_ok=True)
                if request.method == "POST" and kind == "input" and not ALLOW_INPUT_REMOVAL and not copies_only:
                    raise ImageError(403, "Input deletion disabled")
                return fn(roots, body)

        try:
            return await asyncio.to_thread(run)
        except ImageError as exc:
            return web.json_response({"error": str(exc)}, status=exc.status)
        except FileExistsError:
            return web.json_response({"error": "Destination already exists"}, status=409)
        except FileNotFoundError:
            return web.json_response({"error": "Asset not found"}, status=404)
        except OSError:
            logging.exception("Comfyroid storage operation failed")
            return web.json_response({"error": "Storage error"}, status=500)
    return handle


@routes.get("/comfyroid/assets")
@storage_operation
def assets(roots, query):
    kind = query["type"]
    result = asset_listing(roots[kind], kind)
    result["can_remove"] = kind != "input" or ALLOW_INPUT_REMOVAL
    return web.json_response(result, headers={"Cache-Control": "no-store"})


@routes.get("/comfyroid/archive")
@storage_operation
def archived_file(roots, query):
    if query["type"] != "archive":
        raise ImageError(400, "Expected archived file")
    return web.FileResponse(archive_path(roots["archive"], query), headers={
        "Content-Disposition": "attachment", "X-Content-Type-Options": "nosniff",
        "Content-Security-Policy": "default-src 'none'; sandbox",
    })


@routes.post("/comfyroid/asset")
@storage_operation
def change_asset(roots, body):
    manage_asset(roots[body["type"]], body)
    return web.json_response({"success": True})


@routes.post("/comfyroid/transfer")
@storage_operation
def transfer(roots, body):
    return web.json_response({"success": True, "file": transfer_asset(roots, body)})


@routes.post("/comfyroid/delete-all")
@storage_operation
def clear_assets(roots, body):
    return web.json_response({"success": True, "deleted": delete_all(roots, body)})


@routes.get("/comfyroid/song/lyrics")
@storage_operation
def lyrics(roots, body):
    return web.Response(text=song_lyrics(roots[body["type"]], body), headers={"Cache-Control": "no-store"})


@routes.get("/comfyroid/song")
async def song(request):
    query = dict(request.query)

    def open_track():
        roots = storage_roots()
        kind = query.get("type")
        if kind not in roots:
            raise ImageError(400, "Invalid asset type")
        return open_song(roots[kind], query)

    try:
        raw, audio, size = await asyncio.to_thread(open_track)
    except ImageError as exc:
        return web.json_response({"error": str(exc)}, status=exc.status)
    except OSError:
        raise web.HTTPNotFound()

    with raw, audio:
        partial = "Range" in request.headers
        try:
            interval = request.http_range
            start, stop, _ = interval.indices(size)
            if start >= stop:
                raise ValueError()
        except ValueError:
            raise web.HTTPRequestRangeNotSatisfiable(headers={"Content-Range": f"bytes */{size}"})
        response = web.StreamResponse(status=206 if partial else 200)
        response.content_type = "audio/flac"
        response.content_length = stop - start
        response.headers["Accept-Ranges"] = "bytes"
        response.headers["X-Content-Type-Options"] = "nosniff"
        if partial:
            response.headers["Content-Range"] = f"bytes {start}-{stop - 1}/{size}"
        await response.prepare(request)
        if request.method != "HEAD":
            if start:
                await asyncio.to_thread(audio.seek, start)
            remaining = stop - start
            while remaining:
                data = await asyncio.to_thread(audio.read, min(128 * 1024, remaining))
                if not data:
                    break
                await response.write(data)
                remaining -= len(data)
        await response.write_eof()
        return response


@routes.post("/comfyroid/album-asset")
@storage_operation(copies_only=True)
def prepare_album(roots, body):
    return web.json_response(album_asset(roots, body))


class ComfyroidAlbum:
    """Opt-in execution variant. Keep unmodified HanaMusic workflows unchanged."""
    CATEGORY = "Comfyroid"
    FUNCTION = "run"
    OUTPUT_NODE = True
    RETURN_TYPES = ("STRING",)
    RETURN_NAMES = ("summary",)

    @staticmethod
    def provider():
        import nodes
        return nodes.NODE_CLASS_MAPPINGS.get("HanaMusicAlbum")

    @classmethod
    def INPUT_TYPES(cls):
        node = cls.provider()
        return node.INPUT_TYPES() if node else {"required": {}}

    @classmethod
    def IS_CHANGED(cls, **kwargs):
        return float("nan")

    def run(self, **inputs):
        from .album import plan_album, archive_album, verify_release
        node = self.provider()
        if not node:
            raise RuntimeError("ComfyUI-HanaMusic 확장이 필요합니다.")
        with storage_lock:
            roots = storage_roots()
            plan = plan_album(roots, inputs["album"], inputs["songs"], ALLOW_INPUT_REMOVAL)
        result = node().run(**inputs)
        with storage_lock:
            verify_release(roots, result, len(plan[1]))
            archive_album(roots, plan)
        return result


NODE_CLASS_MAPPINGS["ComfyroidAlbum"] = ComfyroidAlbum
