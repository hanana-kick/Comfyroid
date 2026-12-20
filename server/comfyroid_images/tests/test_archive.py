import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from management import (ImageError, archive_path, asset_listing, delete_all,
                        inputs_enabled, list_assets, manage_asset, transfer_asset)


class ArchiveTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.roots = {kind: Path(temp.name) / kind for kind in ("input", "output", "archive")}
        for root in self.roots.values():
            root.mkdir()
        for kind in ("input", "output"):
            (self.roots[kind] / "music").mkdir()
            (self.roots[kind] / "music" / "song.flac").write_text(kind)

    @patch.dict("os.environ", {}, clear=True)
    def test_local_input_opt_in_and_environment_priority(self):
        directory = self.roots["archive"].parent
        config = directory / "comfyroid.local.json"
        self.assertFalse(inputs_enabled(directory))
        for value in ("{", "[]", '{"allow_input_removal":"true"}', '{}'):
            config.write_text(value)
            self.assertFalse(inputs_enabled(directory))
        config.write_text('{"allow_input_removal":true}')
        self.assertTrue(inputs_enabled(directory))
        with patch.dict("os.environ", COMFYROID_DELETE_INPUTS="0"):
            self.assertFalse(inputs_enabled(directory))
        config.unlink()
        with patch.dict("os.environ", COMFYROID_DELETE_INPUTS="1"):
            self.assertTrue(inputs_enabled(directory))

    def item(self, kind):
        return dict(list_assets(self.roots[kind])[0], type=kind)

    def clear_request(self, kind):
        listing = asset_listing(self.roots[kind], kind)
        return dict(type=kind, confirm="delete-all", count=len(listing["files"]), snapshot=listing["snapshot"])

    def test_round_trip_both_origins_and_bulk_isolation(self):
        for kind in ("input", "output"):
            dest = transfer_asset(self.roots, dict(self.item(kind), action="archive"))
            self.assertEqual(archive_path(self.roots["archive"], dest),
                             str(self.roots["archive"] / kind / "music" / "song.flac"))
            self.assertEqual([], list_assets(self.roots[kind]))
            (self.roots[kind] / "new.txt").write_text("new")
        for kind in ("output", "input"):
            self.assertEqual(1, delete_all(self.roots, self.clear_request(kind)))
            self.assertFalse((self.roots[kind] / "new.txt").exists())
            self.assertEqual(2, len(list_assets(self.roots["archive"])))
        for file in list_assets(self.roots["archive"]):
            dest = transfer_asset(self.roots, dict(file, type="archive", action="restore"))
            self.assertEqual(dest["subfolder"], "music")
            self.assertEqual((self.roots[dest["type"]] / "music" / "song.flac").read_text(), dest["type"])

    def test_clear_preserves_unsupported_files_and_other_tab(self):
        root = self.roots["output"]
        for name in ("second.png", "settings.ini", ".hidden.txt"):
            (root / name).write_text("test")
        self.assertEqual(delete_all(self.roots, self.clear_request("output")), 2)
        self.assertTrue((root / "settings.ini").exists())
        self.assertTrue((root / ".hidden.txt").exists())
        self.assertEqual(1, len(list_assets(self.roots["input"])))

    def test_bulk_rejects_stale_or_wrong_confirmation(self):
        request = self.clear_request("output")
        for changes in (dict(type="archive"), dict(type="input"), dict(confirm=False), dict(count=True),
                        dict(count=2), dict(snapshot="wrong")):
            with self.assertRaises(ImageError):
                delete_all(self.roots, dict(request, **changes))
        (self.roots["output"] / "music/song.flac").write_text("replacement")
        with self.assertRaises(ImageError):
            delete_all(self.roots, request)
        self.assertEqual(1, len(list_assets(self.roots["output"])))

    def test_conflict_and_invalid_paths_do_not_overwrite(self):
        item = self.item("input")
        with self.assertRaises(ImageError):
            transfer_asset(self.roots, dict(item, action="archive", version="old"))
        transfer_asset(self.roots, dict(item, action="archive"))
        original = self.roots["input"] / "music/song.flac"
        original.write_text("new")
        with self.assertRaises(FileExistsError):
            transfer_asset(self.roots, dict(self.item("archive"), action="restore"))
        self.assertEqual(original.read_text(), "new")
        for path in ("../input", "input/..", "other", ""):
            with self.assertRaises(ImageError):
                archive_path(self.roots["archive"], dict(item, subfolder=path))
        manage_asset(self.roots["archive"], dict(self.item("archive"), delete=True))
        self.assertEqual([], list_assets(self.roots["archive"]))

    def test_no_link_traversal_or_overlapping_archive(self):
        (self.roots["archive"] / "output").symlink_to(self.roots["input"], target_is_directory=True)
        with self.assertRaises((ImageError, OSError)):
            transfer_asset(self.roots, dict(self.item("output"), action="archive"))
        with self.assertRaises(ImageError):
            delete_all(dict(self.roots, archive=self.roots["output"] / "archive"), self.clear_request("output"))
        self.assertEqual(1, len(list_assets(self.roots["output"])))
