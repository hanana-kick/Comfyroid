"""Archive selected originals after HanaMusic publishes a complete album."""
from contextlib import ExitStack
import os
import stat

from .management import (ImageError, _album_key, _check_component, _is_link,
                         _output_folder, _version, asset_listing, check_roots)


def _originals(roots):
    for kind in ("archive", "input"):
        if not os.path.isdir(roots[kind]):
            continue
        for item in asset_listing(roots[kind], kind)["files"]:
            name = item["filename"]
            if name.lower().endswith(".song"):
                parts = item["subfolder"].split("/") if item["subfolder"] else []
                yield _album_key(kind, parts, name, item["version"]), (kind, parts, name)


def _snapshot(root, parts, name):
    with _output_folder(root, parts) as (path, fd):
        info = os.stat(os.path.join(path, name), dir_fd=fd, follow_symlinks=False)
        if _is_link(info) or not stat.S_ISREG(info.st_mode):
            raise ImageError(409, "Expected a regular song file")
        return _version(info)


def plan_album(roots, album, songs, allow_input):
    check_roots(roots)
    album = album.strip()
    _check_component(album)
    sources = {}
    originals = None
    for line in songs.splitlines():
        path = line.strip()
        if not path:
            continue
        if "/" not in path:
            path = "music_prod_v11f/" + path
        *parts, name = path.removeprefix("./").split("/")
        for part in [*parts, name]:
            _check_component(part)
        if not name.endswith(".song"):
            raise ImageError(400, "Expected .song")
        version = _snapshot(roots["output"], parts, name)
        staged = None
        kind = "output"
        if parts[:1] == ["ComfyroidAlbums"]:
            if originals is None:
                originals = dict(_originals(roots))
            if len(parts) != 2 or parts[1] not in originals:
                raise ImageError(409, "원본이 변경되었거나 이전 버전의 복사본입니다. 곡을 다시 선택하세요.")
            staged = (parts, name, version)
            kind, parts, name = originals[parts[1]]
            if kind == "input" and not allow_input:
                raise ImageError(403, "가져온 파일의 보관 권한이 필요합니다.")
            version = _snapshot(roots[kind], parts, name)
            if _album_key(kind, parts, name, version) != staged[0][1] or name[:-5] != staged[1][:-5]:
                raise ImageError(409, "원본이 변경되었습니다.")
        key = (kind, tuple(parts), name)
        if key in sources:
            raise ImageError(409, "중복된 곡입니다.")
        sources[key] = (version, staged)
    if not sources:
        raise ImageError(400, "수록곡을 선택하세요.")
    return ["output", "albums", album], sources


def _link(src, dst):
    path, fd = src
    target, target_fd = dst
    if os.name == "nt":
        os.link(path, target)
    else:
        os.link(path, target, src_dir_fd=fd, dst_dir_fd=target_fd, follow_symlinks=False)


def _unlink(file):
    os.unlink(file[0], dir_fd=file[1])


def _verify(file, version):
    info = os.stat(file[0], dir_fd=file[1], follow_symlinks=False)
    if _is_link(info) or not stat.S_ISREG(info.st_mode) or _version(info) != version:
        raise ImageError(409, "앨범 생성 중 곡이 변경되었습니다.")


def _same_file(a, b):
    def read(file):
        return open(file[0], "rb", opener=lambda p, flags: os.open(
            p, flags | getattr(os, "O_NOFOLLOW", 0), dir_fd=file[1]))
    with read(a) as left, read(b) as right:
        while True:
            chunk = left.read(1024 * 1024)
            if chunk != right.read(1024 * 1024):
                return False
            if not chunk:
                return True


def verify_release(roots, result, count):
    """HanaMusic returns output/albums/<release> followed by the published filenames."""
    if not isinstance(result, tuple) or len(result) != 1 or not isinstance(result[0], str):
        raise ImageError(409, "앨범 생성 결과를 확인할 수 없습니다.")
    lines = result[0].splitlines()
    if len(lines) != count + 1 or len(set(lines[1:])) != count:
        raise ImageError(409, "완성된 수록곡 개수가 다릅니다.")
    parts = lines[0].split("/")
    if len(parts) != 3 or parts[:2] != ["output", "albums"]:
        raise ImageError(409, "앨범 생성 위치를 확인할 수 없습니다.")
    _check_component(parts[2])
    for name in lines[1:]:
        _check_component(name)
        if not name.endswith(".song"):
            raise ImageError(409, "완성된 곡 파일이 아닙니다.")
        _snapshot(roots["output"], parts[1:], name)


def archive_album(roots, plan):
    folders, sources = plan
    os.makedirs(roots["archive"], exist_ok=True)
    with ExitStack() as stack:
        def locate(kind, parts, name):
            path, fd = stack.enter_context(_output_folder(roots[kind], parts))
            return os.path.join(path, name), fd

        dest, fd = stack.enter_context(_output_folder(roots["archive"], folders, create=True))
        moves, copies = [], []
        for (kind, parts, name), (version, staged) in sources.items():
            source = locate(kind, parts, name)
            _verify(source, version)
            if staged:
                copy = locate("output", *staged[:2])
                _verify(copy, staged[2])
                if not _same_file(source, copy):
                    raise ImageError(409, "복사본과 원본이 일치하지 않습니다.")
                copies.append((copy, staged[2]))
            if kind != "archive" or list(parts) != folders:
                moves.append((source, version, name))

        # Reserve every destination before removing any source. No overwrite on collision.
        linked, removed = [], []
        try:
            for source, version, name in moves:
                for n in range(10000):
                    candidate = name if not n else f"{name[:-5]} ({n}){name[-5:]}"
                    target = os.path.join(dest, candidate), fd
                    try:
                        _link(source, target)
                    except FileExistsError:
                        continue
                    linked.append((source, target, version))
                    break
                else:
                    raise ImageError(409, "앨범에 같은 이름의 곡이 너무 많습니다.")
            for source, target, version in linked:
                _verify(target, version)
                _verify(source, version)
                _unlink(source)
                removed.append((source, target))
        except Exception:
            # If restoring a name fails, leave the archive link intact.
            for source, target in removed:
                _link(target, source)
            for _, target, _ in linked:
                _unlink(target)
            raise
        for copy, version in copies:
            _verify(copy, version)
            _unlink(copy)
