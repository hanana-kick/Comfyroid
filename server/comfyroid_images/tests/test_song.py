from pathlib import Path
import tempfile
import unittest
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

from management import ImageError, list_assets, open_song, song_lyrics, transfer_asset


class SongTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.roots = {kind: Path(temp.name) / kind for kind in ("input", "output", "archive")}
        for directory in self.roots.values():
            directory.mkdir()
        self.path = self.roots["output"] / "Orbit.SONG"
        self.query = dict(type="output", filename=self.path.name)
        self.mix = b"fLaC" + bytes(range(256)) * 1024

    def test_lyrics(self):
        for files, expected in [
            ({"Orbit.TXT": "\ufeff첫 줄\n둘째 줄", "metadata.json": '{"lyrics":"old"}'}, "첫 줄\n둘째 줄"),
            ({"lyrics.txt": "a" * 262145, "metadata.json": '{"lyrics":"노래"}'}, "노래"),
            ({"raw/lyrics.txt": "ignored", "metadata.json": "invalid"}, ""),
            ({"lyrics.txt": b"\xff", "song.json": '{"metadata":{"lyrics":"verse"}}'}, "verse"),
        ]:
            with ZipFile(self.path, "w", compression=ZIP_DEFLATED) as package:
                for name, value in files.items():
                    package.writestr(name, value)
            self.assertEqual(song_lyrics(self.path.parent, self.query), expected)
        with self.assertRaises(ImageError):
            song_lyrics(self.path.parent, dict(self.query, subfolder=".."))

    def test_main_track_and_seek(self):
        for compression in (ZIP_STORED, ZIP_DEFLATED):
            with ZipFile(self.path, "w", compression=compression) as package:
                package.writestr("stems/Orbit.flac", b"fLaCstem")
                package.writestr("raw/take.flac", b"fLaCtake")
                package.writestr("other.flac", b"fLaCother")
                package.writestr("ORBIT.FlAc", self.mix)
                package.writestr("metadata.json", "{}")
            raw, audio, size = open_song(self.path.parent, self.query)
            with raw, audio:
                self.assertEqual(size, len(self.mix))
                self.assertEqual(audio.read(4), b"fLaC")
                audio.seek(96000)
                self.assertEqual(audio.read(), self.mix[96000:])
            self.assertEqual([self.path], list(self.path.parent.iterdir()))

    def test_single_differently_named_mix_in_archive(self):
        with ZipFile(self.path, "w") as package:
            package.writestr("mix.flac", self.mix)
            package.writestr("stems/vocal.flac", b"fLaCstem")
        original = self.path.read_bytes()
        item, = list_assets(self.path.parent)
        dest = transfer_asset(self.roots, dict(item, type="output", action="archive"))
        raw, audio, _ = open_song(self.roots["archive"], dest)
        with raw, audio:
            self.assertEqual(audio.read(), self.mix)
        self.assertEqual((self.roots["archive"] / "output" / self.path.name).read_bytes(), original)

    def test_invalid_or_ambiguous_package(self):
        self.path.write_bytes(b"not a zip")
        with self.assertRaises(ImageError):
            open_song(self.path.parent, self.query)
        for names in (["../Orbit.flac", "stems/test.flac"], ["a.flac", "b.flac"],
                      ["Orbit.flac", "orbit.FLAC"], ["invalid.flac"]):
            with ZipFile(self.path, "w") as package:
                for name in names:
                    package.writestr(name, b"junk" if name == "invalid.flac" else self.mix)
            with self.assertRaises(ImageError):
                open_song(self.path.parent, self.query)
        with self.assertRaises(ImageError):
            open_song(self.path.parent, dict(self.query, subfolder=".."))
