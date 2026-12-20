"""Optional file operations for trusted ComfyUI servers."""

import asyncio
import logging
import os

from aiohttp import web
import folder_paths
from server import PromptServer

from .management import ImageError, list_assets, manage_asset

NODE_CLASS_MAPPINGS = {}
routes = PromptServer.instance.routes
storage_lock = asyncio.Lock()


def storage_root(kind):
    if kind == "input":
        return folder_paths.get_input_directory()
    if kind == "output":
        return folder_paths.get_output_directory()
    raise ImageError(400, "Invalid asset type")


@routes.get("/comfyroid/assets")
async def assets(request):
    try:
        root = storage_root(request.query.get("type"))
        return web.json_response({"files": await asyncio.to_thread(list_assets, root)})
    except ImageError as exc:
        return web.json_response({"error": str(exc)}, status=exc.status)


@routes.post("/comfyroid/asset")
async def change_asset(request):
    if request.content_type != "application/json":
        return web.json_response({"error": "Expected JSON"}, status=415)
    try:
        body = await request.json()
        if not isinstance(body, dict):
            raise ImageError(400, "Expected object")
        root = storage_root(body.get("type"))
        if body["type"] == "input" and os.getenv("COMFYROID_DELETE_INPUTS") != "1":
            raise ImageError(403, "Input deletion disabled")
        async with storage_lock:
            await asyncio.to_thread(manage_asset, root, body)
    except ValueError:
        return web.json_response({"error": "Invalid JSON"}, status=400)
    except ImageError as exc:
        return web.json_response({"error": str(exc)}, status=exc.status)
    except FileExistsError:
        return web.json_response({"error": "Destination already exists"}, status=409)
    except FileNotFoundError:
        return web.json_response({"error": "Asset not found"}, status=404)
    except OSError:
        logging.exception("Comfyroid storage operation failed")
        return web.json_response({"error": "Storage error"}, status=500)
    return web.json_response({"success": True})
