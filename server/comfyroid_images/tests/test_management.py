import copy
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from management import ImageError, manage_asset, list_assets


class ImageTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.source = self.root / "batch" / "1.png"
        self.source.parent.mkdir()
        self.source.write_bytes(b"original")
        self.target = self.source.with_name("새 이름.png")
        self.image = dict(filename=self.source.name, subfolder="batch", type="output")
        self.sibling = dict(self.image, filename="2.png")
        self.node = {"images": [self.image, self.sibling]}
        self.history = {"abc": {"outputs": {"1": self.node}, "prompt": ["preserved"]}}
        self.body = dict(list_assets(self.root)[0], type="output", delete=True)

    def test_audio_delete_preserves_other_outputs(self):
        track = dict(self.image, filename="song.flac")
        path = self.source.with_name(track["filename"])
        path.write_bytes(b"track")
        self.node["audio"] = [track]
        manage_asset(self.root, dict(next(f for f in list_assets(self.root) if f["filename"] == track["filename"]), type="output", delete=True))
        self.assertFalse(path.exists())
        self.assertTrue(self.source.exists())
        self.assertEqual(self.history["abc"]["outputs"]["1"]["audio"], [track])

    def test_input_delete_requires_explicit_action_and_safe_path(self):
        item = dict(list_assets(self.root)[0], type="input")
        for bad in [item, dict(item, delete=True, subfolder=".."), dict(item, delete=True, type="temp")]:
            with self.assertRaises(ImageError):
                manage_asset(self.root, bad)
        self.assertTrue(self.source.exists())
        manage_asset(self.root, dict(item, delete=True))
        self.assertFalse(self.source.exists())

    def apply(self, **overrides):
        body = self.body.copy()
        if "new_name" in overrides:
            body.pop("delete", None)
        body.update(overrides.pop("image", {}))
        manage_asset(self.root, {**body, **overrides})

    def test_rename_preserves_history(self):
        before = copy.deepcopy(self.history)
        self.apply(new_name=self.target.name)
        self.assertFalse(self.source.exists())
        self.assertEqual(self.target.read_bytes(), b"original")
        self.assertEqual(self.history, before)

    def test_delete_independent_of_history(self):
        self.history.clear()
        self.apply()
        self.assertFalse(self.source.exists())
        self.assertEqual(list_assets(self.root), [])

    def test_delete_in_output_root_leaves_other_folders_and_types(self):
        root_file = self.root / "1.png"
        root_file.write_bytes(b"root")
        root_image = {"type": "output", "filename": "1.png"}
        preview = dict(root_image, type="temp")
        self.node["images"] = [root_image, self.image, preview]
        self.apply(image=next(f for f in list_assets(self.root) if not f["subfolder"]))
        self.assertFalse(root_file.exists())
        self.assertTrue(self.source.exists())
        self.assertEqual(self.history["abc"]["outputs"]["1"]["images"], [root_image, self.image, preview])

    def test_replaced_file_is_not_deleted(self):
        self.source.write_bytes(b"replacement")
        with self.assertRaises(ImageError) as caught:
            self.apply()
        self.assertEqual(caught.exception.status, 409)
        self.assertTrue(self.source.exists())

    def test_invalid_path_type_or_implicit_delete(self):
        del self.body["delete"]
        with self.assertRaises(ImageError):
            self.apply()
        self.body["delete"] = True
        for value in ("../escape.png", "/tmp/a.png", r"..\a.png", "a.exe", "", ".file.png", 1):
            with self.subTest(value=value), self.assertRaises(ImageError):
                self.apply(new_name=value)
        for changes in (dict(type="temp"), dict(filename="../1.png"),
                        dict(subfolder="a/../batch"), dict(subfolder="/batch"), dict(filename="x.py")):
            with self.subTest(changes=changes), self.assertRaises(ImageError) as caught:
                self.apply(image=dict(self.image, **changes))
            self.assertEqual(caught.exception.status, 400)
        self.assertTrue(self.source.exists())

    def test_rename_never_overwrites(self):
        before = copy.deepcopy(self.history)
        self.target.write_bytes(b"preserve")
        with self.assertRaises(FileExistsError):
            self.apply(new_name=self.target.name)
        self.assertEqual(self.source.read_bytes(), b"original")
        self.assertEqual(self.target.read_bytes(), b"preserve")
        self.assertEqual(self.history, before)

    def test_missing_file_keeps_history(self):
        before = copy.deepcopy(self.history)
        self.source.unlink()
        with self.assertRaises(FileNotFoundError):
            self.apply()
        self.assertEqual(self.history, before)

    @unittest.skipIf(os.name == "nt", "Windows uses rename instead of link/unlink")
    def test_rename_rolls_back_on_unlink_error(self):
        before = copy.deepcopy(self.history)
        unlink = os.unlink

        def fail_on_source(path, **kwargs):
            if path == self.source.name:
                raise PermissionError()
            unlink(path, **kwargs)

        with patch("management.os.unlink", fail_on_source), self.assertRaises(PermissionError):
            self.apply(new_name=self.target.name)
        self.assertTrue(self.source.exists())
        self.assertFalse(self.target.exists())
        self.assertEqual(self.history, before)

    def test_symlinks_refused_in_file_directory_and_destination(self):
        before = copy.deepcopy(self.history)
        actual = self.root / "actual.png"
        self.source.rename(actual)
        self.source.symlink_to(actual)
        with self.assertRaises(ImageError):
            self.apply()
        self.source.unlink()
        actual.rename(self.source)
        self.target.symlink_to(actual)
        with self.assertRaises(FileExistsError):
            self.apply(new_name=self.target.name)
        directory = self.root / "real"
        self.source.parent.rename(directory)
        self.source.parent.symlink_to(directory, target_is_directory=True)
        with self.assertRaises((OSError, ImageError)):
            self.apply()
        self.assertEqual(self.source.read_bytes(), b"original")
        self.assertEqual(self.history, before)
