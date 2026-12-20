import tempfile
import unittest
from pathlib import Path

from management import ImageError, album_asset, asset_listing


class AlbumTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.roots = {k: Path(tmp.name) / k for k in ("input", "output", "archive")}
        for root in self.roots.values():
            root.mkdir()

    def test_copy(self):
        for kind, name, target in [("input", "a.song", "output"), ("archive", "b.song", "output"),
                                   ("output", "c.PNG", "input"), ("archive", "d.webp", "input")]:
            folder = self.roots[kind] / ("input" if kind == "archive" else "nested")
            folder.mkdir(exist_ok=True)
            source = folder / name
            source.write_bytes(b"original")
            entry = next(f for f in asset_listing(self.roots[kind], kind)["files"] if f["filename"] == name)
            body = dict(entry, type=kind)
            result = album_asset(self.roots, body)
            self.assertEqual(result["type"], target)
            copy = self.roots[target] / result["subfolder"] / result["filename"]
            self.assertEqual(copy.read_bytes(), b"original")
            self.assertEqual(result, album_asset(self.roots, body))
            copy.write_bytes(b"changed")
            self.assertEqual(source.read_bytes(), b"original")
            with self.assertRaises(ImageError):
                album_asset(self.roots, body)
            self.assertEqual(copy.read_bytes(), b"changed")
            with self.assertRaises(ImageError):
                album_asset(self.roots, dict(body, version="stale"))

    def test_invalid(self):
        for name in ["../track.song", "x.mp3", "x.txt", "x.gif"]:
            with self.assertRaises(ImageError):
                album_asset(self.roots, dict(type="input", filename=name))
