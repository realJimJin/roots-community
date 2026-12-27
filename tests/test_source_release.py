"""Exercise source packaging in an isolated Git index with synthetic files."""
from io import BytesIO
from pathlib import Path
import subprocess
import tempfile
import unittest
from zipfile import ZipFile

from tools.source_release import FILES, save_archive, source_archive


class SourceReleaseTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name) / "repo"
        self.root.mkdir()
        self.git("init", "-q")
        for name in FILES:
            self.write(name, "placeholder for " + name)
        self.git("add", "--", *FILES)

    def git(self, *args):
        subprocess.run(["git", *args], cwd=self.root, check=True, capture_output=True)

    def write(self, name, text):
        path = self.root / name
        path.parent.mkdir(exist_ok=True, parents=True)
        path.write_text(text, encoding="utf-8")

    def test_only_explicit_regular_sources_and_stable_bytes(self):
        start = source_archive(self.root)
        for name in (".env", "data/roots.sqlite", "docs/candidate-research.md",
                     "roots/private.py", "scala/private.scala", "tests/private_fixture.py"):
            self.write(name, "PRIVATE FIXTURE")
            self.git("add", "-f", "--", name)
        self.write("roots/untracked.py", "PRIVATE FIXTURE")
        archive = source_archive(self.root)
        self.assertEqual(archive, start)
        with ZipFile(BytesIO(archive)) as z:
            self.assertEqual(z.namelist(), ["ROOTs/" + name for name in sorted(FILES)])
            for item in z.infolist():
                if item.filename != "ROOTs/.gitignore":
                    self.assertFalse(any(part.startswith(".") for part in Path(item.filename).parts))
                self.assertNotIn(b"PRIVATE FIXTURE", z.read(item))
            self.assertIn("ROOTs/LICENSE", z.namelist())
            self.assertIn("ROOTs/scala/project.scala", z.namelist())
            self.assertIn("ROOTs/scala/Main.scala", z.namelist())
            self.assertIn("ROOTs/roots/static/map.js", z.namelist())

    def test_unstaged_or_missing_allowlisted_file_fails(self):
        self.write("README.md", "Unreviewed changes")
        with self.assertRaisesRegex(ValueError, "unstaged"):
            source_archive(self.root)
        self.git("rm", "--cached", "-f", "LICENSE")
        with self.assertRaisesRegex(ValueError, "LICENSE"):
            source_archive(self.root)

    def test_symlink_at_expected_path_fails(self):
        readme = self.root / "README.md"
        readme.unlink()
        readme.symlink_to("../private")
        self.git("add", "README.md")
        with self.assertRaisesRegex(ValueError, "regular"):
            source_archive(self.root)

    def test_no_overwrite_or_in_tree_output(self):
        target = self.root.parent / "source.zip"
        save_archive(self.root, target, b"first")
        with self.assertRaises(FileExistsError):
            save_archive(self.root, target, b"second")
        self.assertEqual(target.read_bytes(), b"first")
        with self.assertRaises(ValueError):
            save_archive(self.root, self.root / "internal.zip", b"internal")
