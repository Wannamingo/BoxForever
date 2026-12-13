import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location("generator", Path(__file__).with_name("generate-xdb-editions.py"))
generator = importlib.util.module_from_spec(spec)
spec.loader.exec_module(generator)


class EditionIndexTests(unittest.TestCase):
    def write_title(self, root, primary, editions):
        path = root / "titles" / generator.directory(int(primary, 16)) / "info.json"
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps({"title_id": primary, "releases": [{"title_id": i} for i in editions]}))

    def test_conflicting_release_id_is_excluded(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            self.write_title(root, "41410001", ["43430003", "44440004"])
            self.write_title(root, "42420002", ["43430003"])
            aliases, ambiguous, count = generator.collect_aliases(root)
            self.assertEqual({0x44440004: 0x41410001}, aliases)
            self.assertEqual([0x43430003], ambiguous)
            self.assertEqual(2, count)

    def test_metadata_change_updates_negative_cache_version(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            self.write_title(root, "41410001", ["42420002"])
            first = generator.render(root, generator.REVISION)
            self.assertEqual(first, generator.render(root, generator.REVISION))
            self.write_title(root, "41410001", ["42420002", "43430003"])
            second = generator.render(root, generator.REVISION)
            version = lambda text: next(line for line in text.splitlines() if "const val VERSION" in line)
            self.assertNotEqual(version(first), version(second))

    def test_primary_id_must_match_its_catalog_directory(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            self.write_title(root, "41410001", [])
            path = root / "titles/AA/001/info.json"
            path.write_text(json.dumps({"title_id": "42420002"}))
            with self.assertRaises(ValueError):
                generator.collect_aliases(root)


if __name__ == "__main__":
    unittest.main()
