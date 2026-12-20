"""File and history operations. No ComfyUI imports needed for tests."""

from contextlib import contextmanager
import os
from pathlib import PureWindowsPath
import stat


IMAGE_EXTENSIONS = {
    ".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".tif", ".tiff",
    ".avif", ".heif", ".heic", ".jxl",
}


ASSET_EXTENSIONS = IMAGE_EXTENSIONS | {
    ".flac", ".mp3", ".wav", ".ogg", ".opus", ".aac", ".m4a", ".aiff", ".wma",
    ".mp4", ".webm", ".mkv", ".mov", ".avi", ".m4v", ".mpeg", ".mpg",
    ".obj", ".stl", ".glb", ".gltf", ".ply", ".txt", ".json", ".csv", ".lrc",
    ".srt", ".vtt", ".md", ".log", ".yaml", ".yml", ".xml", ".html", ".ass", ".abc", ".tsv",
}


class ImageError(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status


def _check_component(value):
    if (not isinstance(value, str) or not value or value.startswith(".")
            or value.endswith((" ", "."))
            or any(ord(c) < 32 or c in '<>:"/\\|?*' or '\ud800' <= c <= '\udfff' for c in value)):
        raise ImageError(400, "Invalid path component")
    if os.name == "nt":
        reserved = (os.path.isreserved(value) if hasattr(os.path, "isreserved")
                    else PureWindowsPath(value).is_reserved())
        if reserved:
            raise ImageError(400, "Invalid Windows filename")


def _check_request(body):
    if not isinstance(body, dict) or "new_name" not in body:
        raise ImageError(400, "Explicit new_name required")
    prompt_id, image, new_name = body.get("prompt_id"), body.get("image"), body["new_name"]
    if not isinstance(prompt_id, str) or not prompt_id:
        raise ImageError(400, "Invalid prompt_id")
    if not isinstance(image, dict) or image.get("type") != "output":
        raise ImageError(400, "Only output images are supported")
    name, folder = image.get("filename"), image.get("subfolder", "")
    _check_component(name)
    if not isinstance(folder, str):
        raise ImageError(400, "Invalid subfolder")
    parts = folder.replace(os.sep, "/").split("/") if folder else []
    for part in parts:
        _check_component(part)
    extension = os.path.splitext(name)[1].lower()
    if extension not in ASSET_EXTENSIONS or (new_name is not None and extension not in IMAGE_EXTENSIONS):
        raise ImageError(400, "Unsupported image type")
    if new_name is not None:
        _check_component(new_name)
        if os.path.splitext(new_name)[1].lower() != extension:
            raise ImageError(400, "Keep the original file extension")
    return prompt_id, name, folder, parts, new_name


def _history_changes(history, prompt_id, name, folder, new_name):
    # Copy only affected nodes. A history entry can share nested data with the
    # executor's cache or other prompts that reused a cached result.
    changes = {}
    for key, entry in history.items():
        outputs = entry.get("outputs", {})
        updated = None
        for node_id, node in outputs.items():
            if not isinstance(node, dict):
                continue
            changed = node.copy()
            for field, values in node.items():
                if not isinstance(values, list):
                    continue
                remaining = []
                for item in values:
                    if (isinstance(item, dict) and item.get("type") == "output"
                            and item.get("subfolder", "") == folder):
                        if item.get("filename") == name:
                            if new_name is not None:
                                remaining.append(dict(item, filename=new_name))
                            continue
                        if new_name is not None and item.get("filename") == new_name:
                            raise ImageError(409, "Destination already referenced by history")
                    remaining.append(item)
                if remaining != values:
                    if remaining or len(node) > 1:
                        changed[field] = remaining
                    else:
                        del changed[field]
            if changed != node:
                if updated is None:
                    updated = outputs.copy()
                if changed:
                    updated[node_id] = changed
                else:
                    del updated[node_id]
        if updated is not None:
            changes[key] = dict(entry, outputs=updated) if updated else None
    if prompt_id not in changes:
        raise ImageError(404, "No matching output in this prompt's history")
    return changes


def _is_link(info):
    return stat.S_ISLNK(info.st_mode) or (
        getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT
    )


@contextmanager
def _output_folder(root, parts):
    if os.name == "nt":
        # Windows has no dir_fd support. Reject junctions as well as symlinks.
        path = root
        for part in ["", *parts]:
            path = os.path.join(path, part) if part else path
            if _is_link(os.lstat(path)):
                raise ImageError(400, "Linked output directories are not allowed")
        yield path, None
        return

    # Anchor all operations to the same directory, with no symlink traversal.
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    fd = os.open(root, flags)
    try:
        for part in parts:
            child = os.open(part, flags, dir_fd=fd)
            os.close(fd)
            fd = child
        yield "", fd
    finally:
        os.close(fd)


def _modify_file(root, parts, name, new_name):
    with _output_folder(root, parts) as (path, fd):
        source = os.path.join(path, name)
        info = os.stat(source, dir_fd=fd, follow_symlinks=False)
        if _is_link(info) or not stat.S_ISREG(info.st_mode):
            raise ImageError(400, "Expected a regular image file")
        if new_name is None:
            os.unlink(source, dir_fd=fd)
            return
        target = os.path.join(path, new_name)
        if os.name == "nt":
            os.rename(source, target)  # Windows refuses to replace an existing file.
            return

        # POSIX rename can silently overwrite. link creates the new name only
        # if unused, even if another process saves a file at the same instant.
        os.link(source, target, src_dir_fd=fd, dst_dir_fd=fd, follow_symlinks=False)
        try:
            os.unlink(source, dir_fd=fd)
        except OSError:
            os.unlink(target, dir_fd=fd)
            raise


def manage_image(queue, output_dir, body):
    prompt_id, name, folder, parts, new_name = _check_request(body)
    with queue.mutex:
        changes = _history_changes(queue.history, prompt_id, name, folder, new_name)
        _modify_file(output_dir, parts, name, new_name)
        for key, entry in changes.items():
            if entry is None:
                del queue.history[key]
            else:
                queue.history[key] = entry

def delete_input(root, body):
    if not isinstance(body, dict) or body.get("type") != "input" or body.get("delete") is not True:
        raise ImageError(400, "Explicit input deletion required")
    name = body.get("filename")
    _check_component(name)
    folder = body.get("subfolder", "")
    if not isinstance(folder, str) or os.path.splitext(name)[1].lower() not in ASSET_EXTENSIONS:
        raise ImageError(400, "Invalid input asset")
    parts = folder.split("/") if folder else []
    for part in parts:
        _check_component(part)
    _modify_file(root, parts, name, None)
