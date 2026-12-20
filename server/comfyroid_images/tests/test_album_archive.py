import importlib.util
import sys
import tempfile
import unittest
from pathlib import Path
from types import ModuleType
from unittest.mock import patch

import management as storage

# Load the plugin as a package without starting ComfyUI.
module_path = Path(__file__).resolve().parents[1] / "__init__.py"
spec = importlib.util.spec_from_file_location("fixture_plugin", module_path)
plugin = importlib.util.module_from_spec(spec)
routes = ModuleType("routes")
routes.post = routes.get = lambda path: lambda fn: fn
server = ModuleType("server")
server.PromptServer = type("PromptServer", (), {"instance": type("Server", (), {"routes": routes})})
aiohttp = ModuleType("aiohttp")
aiohttp.web = ModuleType("web")
with patch.dict(sys.modules, {"fixture_plugin": plugin, "fixture_plugin.management": storage,
                             "aiohttp": aiohttp, "folder_paths": ModuleType("paths"), "server": server}):
    spec.loader.exec_module(plugin)
    from fixture_plugin import album


class ArchiveAlbumTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.roots = {k: Path(tmp.name) / k for k in ("input", "output", "archive")}
        for path in self.roots.values():
            path.mkdir()
        self.dest = self.roots["archive"] / "output/albums/테스트"
        self.files = []
        self.tracks = []
        for kind, name in [("input", "demo.song"), ("archive", "input/old/demo.song"),
                           ("output", "music_prod_v11f/last.song")]:
            path = self.roots[kind] / name
            path.parent.mkdir(exist_ok=True, parents=True)
            path.write_text(kind)
            self.files.append(path)
            if kind == "output":
                self.tracks.append(path.name)
            else:
                item = storage.asset_listing(self.roots[kind], kind)["files"][0]
                ref = storage.album_asset(self.roots, dict(item, type=kind))
                self.tracks.append(ref["subfolder"] + "/" + ref["filename"])
        self.songs = "\n".join(self.tracks)

    def plan(self):
        return album.plan_album(self.roots, "테스트", self.songs, True)

    def run_node(self, producer):
        with patch.dict(sys.modules, {"fixture_plugin": plugin, "fixture_plugin.album": album}), \
                patch.object(plugin, "storage_roots", return_value=self.roots), \
                patch.object(plugin, "ALLOW_INPUT_REMOVAL", True), \
                patch.object(plugin.ComfyroidAlbum, "provider", return_value=producer):
            return plugin.ComfyroidAlbum().run(album="테스트", songs=self.songs)

    def test_mixed_and_collision(self):
        self.dest.mkdir(parents=True)
        (self.dest / "demo.song").write_text("previous")

        release = self.roots["output"] / "albums/completed"
        reply = ("output/albums/completed\n01.song\n02.song\n03.song",)

        class Produce:
            def run(self, **kwargs):
                release.mkdir(parents=True)
                for name in reply[0].splitlines()[1:]:
                    (release / name).write_text("new")
                return reply

        self.assertEqual(self.run_node(Produce), reply)
        self.assertEqual((self.dest / "demo.song").read_text(), "previous")
        self.assertEqual({p.read_text() for p in self.dest.iterdir()}, {"previous", "input", "output", "archive"})
        self.assertTrue(all(not p.exists() for p in self.files))
        self.assertEqual(len(storage.list_assets(self.roots["output"])), 3)
        self.assertEqual(len(storage.asset_listing(self.roots["archive"], "archive")["files"]), 4)

    def test_producer_failure(self):
        class Failed:
            def run(self, **kwargs):
                raise RuntimeError("failed")
        with self.assertRaises(RuntimeError):
            self.run_node(Failed)
        self.assertTrue(all(p.exists() for p in self.files))
        self.assertFalse(self.dest.exists())

    def test_incomplete_release(self):
        class Incomplete:
            def run(self, **kwargs):
                return ("output/albums/completed\n01.song",)
        with self.assertRaises(storage.ImageError):
            self.run_node(Incomplete)
        self.assertTrue(all(p.exists() for p in self.files))

    def test_rollback(self):
        original = album._unlink
        count = 0

        def fail_second(file):
            nonlocal count
            count += 1
            if count == 2:
                raise OSError("storage failure")
            original(file)

        with patch.object(album, "_unlink", fail_second), self.assertRaises(OSError):
            album.archive_album(self.roots, self.plan())
        self.assertTrue(all(p.exists() for p in self.files))
        self.assertEqual(list(self.dest.iterdir()), [])

    def test_stale_and_forbidden(self):
        with self.assertRaises(storage.ImageError):
            album.plan_album(self.roots, "테스트", self.songs, False)
        for invalid in ("", "../outside", "a/b"):
            with self.assertRaises(storage.ImageError):
                album.plan_album(self.roots, invalid, self.songs, True)
        plan = self.plan()
        self.files[-1].write_text("new version")
        with self.assertRaises(storage.ImageError):
            album.archive_album(self.roots, plan)
        self.assertTrue(all(p.exists() for p in self.files))
