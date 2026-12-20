import copy
import os
from pathlib import Path
import tempfile
from threading import Lock
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from management import ImageError, manage_image, delete_input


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
        self.queue = SimpleNamespace(history=self.history, mutex=Lock())
        self.body = dict(prompt_id="abc", image=self.image, new_name=None)

    def test_audio_delete_preserves_other_outputs(self):
        track = dict(self.image, filename="song.flac")
        path = self.source.with_name(track["filename"])
        path.write_bytes(b"track")
        self.node["audio"] = [track]
        self.apply(image=track)
        self.assertFalse(path.exists())
        self.assertTrue(self.source.exists())
        self.assertEqual(self.history["abc"]["outputs"]["1"]["audio"], [])

    def test_input_delete_requires_explicit_action_and_safe_path(self):
        item = dict(self.image, type="input")
        for bad in [item, dict(item, delete=True, subfolder=".."), dict(item, delete=True, type="output")]:
            with self.assertRaises(ImageError):
                delete_input(self.root, bad)
        self.assertTrue(self.source.exists())
        delete_input(self.root, dict(item, delete=True))
        self.assertFalse(self.source.exists())

    def apply(self, **overrides):
        manage_image(self.queue, self.root, {**self.body, **overrides})

    def test_rename_all_references_preserves_cache_and_other_images(self):
        self.history["xyz"] = {"outputs": {"2": self.node}}
        self.apply(new_name=self.target.name)
        self.assertFalse(self.source.exists())
        self.assertEqual(self.target.read_bytes(), b"original")
        for entry in self.history.values():
            node = next(iter(entry["outputs"].values()))
            self.assertEqual(node["images"], [dict(self.image, filename=self.target.name), self.sibling])
        self.assertEqual(self.image["filename"], "1.png")
        self.assertEqual(self.node["images"], [self.image, self.sibling])
        self.assertEqual(self.history["abc"]["prompt"], ["preserved"])

    def test_delete_preserves_siblings_and_removes_empty_prompts(self):
        self.history["xyz"] = {"outputs": {"2": {"images": [self.image]}}}
        self.history["abc"]["outputs"]["3"] = {"images": [self.image], "text": ["note"]}
        self.apply()
        self.assertFalse(self.source.exists())
        self.assertNotIn("xyz", self.history)
        self.assertEqual(self.history["abc"]["outputs"], {
            "1": {"images": [self.sibling]}, "3": {"images": [], "text": ["note"]},
        })

    def test_delete_in_output_root_leaves_other_folders_and_types(self):
        root_file = self.root / "1.png"
        root_file.write_bytes(b"root")
        root_image = {"type": "output", "filename": "1.png"}
        preview = dict(root_image, type="temp")
        self.node["images"] = [root_image, self.image, preview]
        self.apply(image=dict(root_image, subfolder=""))
        self.assertFalse(root_file.exists())
        self.assertTrue(self.source.exists())
        self.assertEqual(self.history["abc"]["outputs"]["1"]["images"], [self.image, preview])

    def test_missing_or_wrong_prompt_cannot_delete(self):
        before = copy.deepcopy(self.history)
        for changes in (dict(prompt_id="missing"), dict(image=dict(self.image, filename="3.png"))):
            with self.assertRaises(ImageError) as caught:
                self.apply(**changes)
            self.assertEqual(caught.exception.status, 404)
        self.assertTrue(self.source.exists())
        self.assertEqual(self.history, before)

    def test_invalid_path_type_or_implicit_delete(self):
        del self.body["new_name"]
        with self.assertRaises(ImageError):
            self.apply()
        self.body["new_name"] = None
        for value in ("../escape.png", "/tmp/a.png", r"..\a.png", "a.exe", "", ".file.png", 1):
            with self.subTest(value=value), self.assertRaises(ImageError):
                self.apply(new_name=value)
        for changes in (dict(type="temp"), dict(type="input"), dict(filename="../1.png"),
                        dict(subfolder="a/../batch"), dict(subfolder="/batch"), dict(filename="x.py")):
            with self.subTest(changes=changes), self.assertRaises(ImageError) as caught:
                self.apply(image=dict(self.image, **changes))
            self.assertEqual(caught.exception.status, 400)
        self.assertTrue(self.source.exists())

    def test_rename_never_overwrites_or_reuses_stale_history_name(self):
        before = copy.deepcopy(self.history)
        self.target.write_bytes(b"preserve")
        with self.assertRaises(FileExistsError):
            self.apply(new_name=self.target.name)
        with self.assertRaises(ImageError) as caught:
            self.apply(new_name=self.sibling["filename"])
        self.assertEqual(caught.exception.status, 409)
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
            self.assertTrue(self.queue.mutex.locked())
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
