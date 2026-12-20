"""Storage operations. No ComfyUI imports needed for tests."""

from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import PureWindowsPath
import stat
import zipfile
import zlib


IMAGE_EXTENSIONS = {
    ".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".tif", ".tiff",
    ".avif", ".heif", ".heic", ".jxl",
}


ASSET_EXTENSIONS = IMAGE_EXTENSIONS | {
    ".song", ".flac", ".mp3", ".wav", ".ogg", ".opus", ".aac", ".m4a", ".aiff", ".wma",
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
def _output_folder(root, parts, create=False):
    if os.name == "nt":
        # Windows has no dir_fd support. Reject junctions as well as symlinks.
        path = root
        for part in ["", *parts]:
            path = os.path.join(path, part) if part else path
            if create and part:
                os.makedirs(path, exist_ok=True)
            if _is_link(os.lstat(path)):
                raise ImageError(400, "Linked output directories are not allowed")
        yield path, None
        return

    # Anchor all operations to the same directory, with no symlink traversal.
    flags = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW
    fd = os.open(root, flags)
    try:
        for part in parts:
            if create:
                try:
                    os.mkdir(part, dir_fd=fd)
                except FileExistsError:
                    pass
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


def _asset_parts(body):
    if not isinstance(body, dict) or body.get("type") not in ("input", "output", "archive"):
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
    if body["type"] == "archive" and (not parts or parts[0] not in ("input", "output")):
        raise ImageError(400, "Missing archive origin")
    return parts, name


def manage_asset(root, body):
    parts, name = _asset_parts(body)
    extension = os.path.splitext(name)[1].lower()
    if body.get("delete") is True and "new_name" not in body:
        destination = None
    elif body["type"] in ("output", "archive") and "delete" not in body:
        destination = body.get("new_name")
        _check_component(destination)
        if os.path.splitext(destination)[1].lower() != extension:
            raise ImageError(400, "Keep the original extension")
    else:
        raise ImageError(400, "Specify a single action")
    _modify_file(root, parts, name, destination, body.get("version"))


def inputs_enabled(directory):
    override = os.getenv("COMFYROID_DELETE_INPUTS")
    if override is not None:
        return override == "1"
    try:
        with open(os.path.join(directory, "comfyroid.local.json"), encoding="utf-8") as config:
            values = json.load(config)
    except (OSError, ValueError):
        return False
    return isinstance(values, dict) and values.get("allow_input_removal") is True


def check_roots(roots):
    # The archive must never fall inside a directory that can be cleared.
    paths = [os.path.normcase(os.path.realpath(roots[k])) for k in ("input", "output", "archive")]
    for i, path in enumerate(paths):
        for other in paths[:i]:
            try:
                common = os.path.commonpath([path, other])
            except ValueError:  # Different Windows drives
                continue
            if common in (path, other):
                raise ImageError(409, "Asset directories must be separate")


def asset_listing(root, kind):
    files = list_assets(root)
    if kind == "archive":
        files = [f for f in files if f["subfolder"].split("/")[0] in ("input", "output")]
        return {"files": files}
    if kind not in ("input", "output"):
        raise ImageError(400, "Invalid asset type")
    items = sorted((f["subfolder"], f["filename"], f["version"]) for f in files)
    snapshot = hashlib.sha256(json.dumps([kind, items]).encode()).hexdigest()
    return {"files": files, "snapshot": snapshot}


def delete_all(roots, body):
    kind = body.get("type")
    if kind not in ("input", "output") or body.get("confirm") != "delete-all":
        raise ImageError(400, "Specify input or output and confirm deletion")
    check_roots(roots)
    root = roots[kind]
    listing = asset_listing(root, kind)
    files = listing["files"]
    if (body.get("snapshot") != listing["snapshot"] or type(body.get("count")) is not int
            or body["count"] != len(files) or not files):
        raise ImageError(409, "Refresh the list and confirm again")
    # Preflight all names before removing any. Each unlink also checks the file version.
    targets = [dict(f, type=kind, delete=True) for f in files]
    for target in targets:
        _asset_parts(target)
    for target in targets:
        manage_asset(root, target)
    return len(files)


def transfer_asset(roots, body):
    check_roots(roots)
    parts, name = _asset_parts(body)
    kind = body["type"]
    if kind == "archive" and body.get("action") == "restore":
        target, folders = parts[0], parts[1:]
    elif kind in ("input", "output") and body.get("action") == "archive":
        target, folders = "archive", [kind, *parts]
    else:
        raise ImageError(400, "Invalid transfer")
    with _output_folder(roots[kind], parts) as (path, fd):
        source = os.path.join(path, name)
        info = os.stat(source, dir_fd=fd, follow_symlinks=False)
        if _is_link(info) or not stat.S_ISREG(info.st_mode) or _version(info) != body.get("version"):
            raise ImageError(409, "File changed since listing")
        with _output_folder(roots[target], folders, create=True) as (dst, dst_fd):
            destination = os.path.join(dst, name)
            if os.name == "nt":
                os.rename(source, destination)
            else:
                # No replacement, including when another process creates the destination.
                os.link(source, destination, src_dir_fd=fd, dst_dir_fd=dst_fd, follow_symlinks=False)
                try:
                    os.unlink(source, dir_fd=fd)
                except OSError:
                    os.unlink(destination, dir_fd=dst_fd)
                    raise
    return dict(type=target, filename=name, subfolder="/".join(folders))


def archive_path(root, query):
    parts, name = _asset_parts(dict(query, type="archive"))
    with _output_folder(root, parts) as (path, fd):
        info = os.stat(os.path.join(path, name), dir_fd=fd, follow_symlinks=False)
        if _is_link(info) or not stat.S_ISREG(info.st_mode):
            raise ImageError(404, "Missing file")
    return os.path.join(root, *parts, name)


def _song_stream(root, query):
    parts, name = _asset_parts(query)
    if not name.lower().endswith(".song"):
        raise ImageError(400, "Expected a song package")
    with _output_folder(root, parts) as (path, fd):
        source = os.path.join(path, name)
        info = os.stat(source, dir_fd=fd, follow_symlinks=False)
        if _is_link(info) or not stat.S_ISREG(info.st_mode):
            raise ImageError(400, "Expected a regular song file")
        flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_BINARY", 0)
        raw = os.fdopen(os.open(source, flags, dir_fd=fd), "rb")
    return raw, name


def song_lyrics(root, query):
    raw, name = _song_stream(root, query)
    limit = 256 * 1024
    stem = name[:-5].casefold()
    try:
        with raw, zipfile.ZipFile(raw) as package:
            members = {m.filename.casefold(): m for m in package.infolist()
                       if "/" not in m.filename and "\\" not in m.filename and not m.filename.startswith(".")}
            candidates = [stem + ".lyrics.txt", "lyrics.txt", stem + ".txt", stem + ".lrc", "lyrics.lrc",
                          "lyrics.json", "metadata.json", stem + ".json", "song.json", "meta.json"]
            # A package can be renamed after creation.
            for suffix in (".txt", ".lrc", ".json"):
                names = [key for key in members if key.endswith(suffix)]
                if len(names) == 1:
                    candidates.extend(names)
            for key in dict.fromkeys(candidates):
                entry = members.get(key)
                if (not entry or entry.flag_bits & 1 or entry.file_size > limit
                        or entry.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED)):
                    continue
                try:
                    with package.open(entry) as stream:
                        data = stream.read(limit + 1)
                    if len(data) > limit:
                        continue
                    text = data.decode("utf-8-sig")
                    if key.endswith(".json"):
                        obj = json.loads(text)
                        if not isinstance(obj, dict):
                            continue
                        text = obj.get("lyrics")
                        if not text and isinstance(obj.get("metadata"), dict):
                            text = obj["metadata"].get("lyrics")
                    if isinstance(text, str) and text.strip():
                        return text.strip()
                except (ValueError, RecursionError):
                    continue
            return ""
    except (zipfile.BadZipFile, EOFError, zlib.error, NotImplementedError, UnicodeError) as exc:
        raise ImageError(422, "Invalid song package") from exc


def open_song(root, query):
    """Return the package stream, seekable FLAC member and audio size. Close both streams."""
    raw, name = _song_stream(root, query)
    try:
        # The caller owns both streams. No member is written to disk.
        with zipfile.ZipFile(raw) as package:
            tracks = [m for m in package.infolist() if m.filename.lower().endswith(".flac")
                      and "/" not in m.filename and "\\" not in m.filename and not m.filename.startswith(".")]
            expected = name[:-5].casefold() + ".flac"
            matches = [m for m in tracks if m.filename.casefold() == expected] or tracks
            if len(matches) != 1:
                raise ImageError(422, "Missing or ambiguous main FLAC")
            track = matches[0]
            if (track.flag_bits & 1 or track.compress_type not in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED)
                    or not 4 <= track.file_size <= 1024 ** 3):
                raise ImageError(422, "Unsupported song track")
            audio = package.open(track)
            if audio.read(4) != b"fLaC":
                audio.close()
                raise ImageError(422, "Invalid FLAC header")
            audio.seek(0)
            return raw, audio, track.file_size
    except (zipfile.BadZipFile, EOFError, zlib.error, NotImplementedError, UnicodeError) as exc:
        raw.close()
        raise ImageError(422, "Invalid song package") from exc
    except Exception:
        raw.close()
        raise


def _album_key(kind, parts, name, version):
    return hashlib.sha256(json.dumps([kind, parts, name, version]).encode()).hexdigest()[:24]


def album_asset(roots, body):
    """Copy only between the roots required by HanaMusicAlbum, never move an original."""
    import shutil

    check_roots(roots)
    parts, name = _asset_parts(body)
    kind = body["type"]
    ext = os.path.splitext(name)[1].lower()
    if ext == ".song":
        target = "output"
        name_out = name[:-5] + ".song"
    elif ext in (".png", ".jpg", ".jpeg", ".webp"):
        target = "input"
        name_out = name
    else:
        raise ImageError(400, "Unsupported album asset")
    if kind == target and name == name_out:
        raise ImageError(400, "File already in destination storage")

    with _output_folder(roots[kind], parts) as (src, fd):
        source = os.path.join(src, name)
        info = os.stat(source, dir_fd=fd, follow_symlinks=False)
        if _is_link(info) or not stat.S_ISREG(info.st_mode) or _version(info) != body.get("version"):
            raise ImageError(409, "File changed since listing")
        key = _album_key(kind, parts, name, _version(info))
        folders = ["ComfyroidAlbums", key]
        with _output_folder(roots[target], folders, create=True) as (dst, out_fd):
            dest = os.path.join(dst, name_out)

            def opener(directory):
                return lambda p, flags: os.open(p, flags | getattr(os, "O_NOFOLLOW", 0), dir_fd=directory)

            with open(source, "rb", opener=opener(fd)) as original:
                if _version(os.fstat(original.fileno())) != _version(info):
                    raise ImageError(409, "Source changed")
                try:
                    copy = open(dest, "xb", opener=opener(out_fd))
                except FileExistsError:
                    existing = os.stat(dest, dir_fd=out_fd, follow_symlinks=False)
                    if _is_link(existing) or not stat.S_ISREG(existing.st_mode):
                        raise ImageError(409, "Invalid album copy")
                    with open(dest, "rb", opener=opener(out_fd)) as prior:
                        while True:
                            chunk = original.read(1024 * 1024)
                            if chunk != prior.read(1024 * 1024):
                                raise ImageError(409, "Album copy was edited")
                            if not chunk:
                                break
                else:
                    try:
                        with copy:
                            shutil.copyfileobj(original, copy, 1024 * 1024)
                            if _version(os.fstat(original.fileno())) != _version(info):
                                raise ImageError(409, "Source changed")
                    except Exception:
                        os.unlink(dest, dir_fd=out_fd)
                        raise
    return dict(type=target, filename=name_out, subfolder="/".join(folders))
