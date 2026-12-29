"""Run after Gradle publish to cover the actual Maven publications."""

from io import BytesIO
import json
import unittest
from zipfile import ZIP_STORED, ZipFile

import package_release as release


class DistributionTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.revision, cls.files = release.committed_files()
        cls.meta = release.manifest(cls.revision, cls.files)
        cls.maven = release.maven_archive(release.ROOT / "build/repository", cls.meta, cls.files)

    def test_source_archive_is_reproducible_and_excludes_build_inputs(self):
        raw = release.source_archive(self.meta, self.files)
        reverse = dict(reversed(self.files.items()))
        self.assertEqual(raw, release.source_archive(release.manifest(self.revision, reverse), reverse))
        with ZipFile(BytesIO(raw)) as bundle:
            self.assertEqual({"manifest.json", *self.files}, set(bundle.namelist()))
            for entry in bundle.infolist():
                self.assertEqual(ZIP_STORED, entry.compress_type)
                self.assertEqual(0o100644, entry.external_attr >> 16)
            meta = json.loads(bundle.read("manifest.json"))
            self.assertEqual(self.revision, meta["revision"])
            self.assertEqual(self.files.keys(), meta["sha256"].keys())
            for path, expected in meta["sha256"].items():
                self.assertEqual(expected, release.digest(bundle.read(path)))
                self.assertTrue(path in {"LICENSE", "gradle.properties", release.JSON_SOURCE}
                                or path.endswith("/contract.sha256")
                                or "/src/" in path and not path.startswith("json/") and path.endswith(".kt"))

    def test_missing_or_duplicate_versions_are_rejected(self):
        props = self.files["gradle.properties"]
        for invalid in (b"", props + b"\nadapterBundleVersion=1.0.0\n", props + b"\nmapVersion=2.1.0\n",
                        props.replace(b"mapVersion=", b"mapVersion=01.")):
            with self.assertRaises(ValueError):
                release.manifest(self.revision, {**self.files, "gradle.properties": invalid})

    def test_maven_contains_only_expected_coordinates(self):
        with ZipFile(BytesIO(self.maven)) as bundle:
            expected = set()
            for module, info in self.meta["modules"].items():
                version = info["version"]
                base = f"com/sh1roko/sdjupocket/adapters/sdju-{module}/{version}/sdju-{module}-{version}"
                expected.update(base + ext for ext in (".module", ".pom", ".jar", "-sources.jar"))
            self.assertEqual(expected, set(bundle.namelist()))
            self.assertEqual(["epay"], self.meta["modules"]["card"]["requires"])
            self.assertEqual(["json"], self.meta["modules"]["epay"]["requires"])

    def test_stale_jars_and_dependency_mismatches_are_rejected(self):
        modules = self.meta["modules"]
        version = modules["card"]["version"]
        base = f"com/sh1roko/sdjupocket/adapters/sdju-card/{version}/sdju-card-{version}"
        with ZipFile(BytesIO(self.maven)) as bundle:
            parts = {ext: bundle.read(base + ext) for ext in (".module", ".pom", ".jar", "-sources.jar")}
        with self.assertRaisesRegex(ValueError, "JAR"):
            release.check_publication("card", modules, self.files, {**parts, ".jar": b"stale"})
        wrong = {**modules, "card": {**modules["card"], "requires": []}}
        with self.assertRaisesRegex(ValueError, "dependencies"):
            release.check_publication("card", wrong, self.files, parts)
        for variant_name in ("apiElements", "runtimeElements"):
            metadata = json.loads(parts[".module"])
            variant = next(v for v in metadata["variants"] if v["name"] == variant_name)
            variant["dependencies"] = [d for d in variant["dependencies"] if d["group"] != release.GROUP]
            with self.subTest(missing=variant_name), self.assertRaisesRegex(ValueError, variant_name):
                release.check_publication("card", modules, self.files, {**parts, ".module": json.dumps(metadata)})
        with self.assertRaisesRegex(ValueError, "POM"):
            pom = parts[".pom"].replace(b"<scope>compile</scope>", b"<scope>runtime</scope>")
            release.check_publication("card", modules, self.files, {**parts, ".pom": pom})
        stale = {**self.files, "card/src/main/kotlin/Changed.kt": b"updated"}
        with self.assertRaisesRegex(ValueError, "sources"):
            release.check_publication("card", modules, stale, parts)


if __name__ == "__main__":
    unittest.main()
