"""Optional ComfyUI custom node package for managing completed image outputs."""

import asyncio
import logging

from aiohttp import web
import folder_paths
from server import PromptServer

from .management import ImageError, manage_image


NODE_CLASS_MAPPINGS = {}
routes = PromptServer.instance.routes


@routes.get("/comfyroid/capabilities")
async def capabilities(request):
    return web.json_response({"image_management": True})


@routes.post("/comfyroid/image")
async def change_image(request):
    def error(status, message):
        return web.json_response({"success": False, "error": message}, status=status)

    if request.content_type != "application/json":
        return error(415, "Expected application/json")
    try:
        body = await request.json()
    except (ValueError, LookupError):
        return error(400, "Invalid JSON")

    try:
        await asyncio.to_thread(
            manage_image, PromptServer.instance.prompt_queue,
            folder_paths.get_output_directory(), body,
        )
    except ImageError as exc:
        return error(exc.status, str(exc))
    except FileExistsError:
        return error(409, "Destination already exists")
    except FileNotFoundError:
        return error(404, "Image not found")
    except OSError:
        logging.exception("Comfyroid image operation failed")
        return error(500, "Could not modify output file")
    return web.json_response({"success": True})
