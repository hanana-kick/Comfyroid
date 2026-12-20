"""Storage operations. No ComfyUI imports needed for tests."""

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


def _modify_file(root, parts, name, new_name, version):
    with _output_folder(root, parts) as (path, fd):
        source = os.path.join(path, name)
        info = os.stat(source, dir_fd=fd, follow_symlinks=False)
        if _is_link(info) or not stat.S_ISREG(info.st_mode):
            raise ImageError(400, "Expected a regular image file")
        if version != _version(info):
            raise ImageError(409, "File changed since listing")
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


def _version(info):
    return f"{info.st_mtime_ns}:{info.st_size}:{info.st_ino}"


def list_assets(root):
    if _is_link(os.lstat(root)):
        raise ImageError(400, "Linked root not allowed")
    result = []
    for path, dirs, names in os.walk(root):
        dirs[:] = [d for d in dirs if not d.startswith(".") and not _is_link(os.lstat(os.path.join(path, d)))]
        folder = os.path.relpath(path, root).replace(os.sep, "/")
        for name in names:
            if name.startswith(".") or os.path.splitext(name)[1].lower() not in ASSET_EXTENSIONS:
                continue
            try:
                info = os.lstat(os.path.join(path, name))
            except FileNotFoundError:
                continue
            if not _is_link(info) and stat.S_ISREG(info.st_mode):
                result.append(dict(filename=name, subfolder="" if folder == "." else folder,
                                   modified=info.st_mtime_ns // 1_000_000, version=_version(info)))
    return sorted(result, key=lambda item: item["modified"], reverse=True)


def manage_asset(root, body):
    if not isinstance(body, dict) or body.get("type") not in ("input", "output"):
        raise ImageError(400, "Invalid asset type")
    name = body.get("filename")
    _check_component(name)
    folder = body.get("subfolder", "")
    extension = os.path.splitext(name)[1].lower()
    if not isinstance(folder, str) or extension not in ASSET_EXTENSIONS:
        raise ImageError(400, "Invalid asset")
    parts = folder.split("/") if folder else []
    for part in parts:
        _check_component(part)
    if body.get("delete") is True and "new_name" not in body:
        destination = None
    elif body["type"] == "output" and "delete" not in body:
        destination = body.get("new_name")
        _check_component(destination)
        if os.path.splitext(destination)[1].lower() != extension:
            raise ImageError(400, "Keep the original extension")
    else:
        raise ImageError(400, "Specify a single action")
    _modify_file(root, parts, name, destination, body.get("version"))
