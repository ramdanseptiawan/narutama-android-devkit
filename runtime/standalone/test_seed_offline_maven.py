import hashlib
import json
import tempfile
import unittest
import zipfile
from pathlib import Path

from package_dev_payload import write_payload_version
from seed_offline_maven import cache_artifacts, seed_payload


class SeedOfflineMavenTest(unittest.TestCase):
    def test_uses_published_artifact_urls_from_gradle_module_metadata(self):
        with tempfile.TemporaryDirectory() as directory:
            home = Path(directory)
            cache = home / "caches/modules-2/files-2.1/org.example/library-android/1"
            content = next(
                f"release AAR {i}".encode()
                for i in range(1000)
                if hashlib.sha1(f"release AAR {i}".encode()).hexdigest().startswith("0")
            )
            checksum = hashlib.sha1(content).hexdigest()
            aar = cache / checksum.lstrip("0") / "library-release.aar"
            aar.parent.mkdir(parents=True)
            aar.write_bytes(content)
            metadata = cache / "metadata" / "library-android-1.module"
            metadata.parent.mkdir()
            metadata.write_text(json.dumps({"variants": [
                {"files": [{"name": aar.name, "url": "library-android-1.aar", "sha1": checksum}]}
            ]}))

            files = cache_artifacts([home])

            self.assertEqual(aar, files["maven/org/example/library-android/1/library-android-1.aar"])
            self.assertNotIn("maven/org/example/library-android/1/library-release.aar", files)

    def test_adds_missing_artifacts_without_replacing_bundled_files(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            base = root / "base"
            assets = base / "assets/narutama-embedded"
            native = base / "jniLibs/arm64-v8a"
            assets.mkdir(parents=True)
            native.mkdir(parents=True)
            (assets / "version").write_text("old")
            (assets / "native.tsv").write_text("file\tbin/git\tlibgit.so\n")
            (native / "libgit.so").write_bytes(b"native")
            archive = assets / "payload.zip"
            with zipfile.ZipFile(archive, "w") as payload:
                payload.writestr("jdk/release", "JAVA_VERSION=17\n")
                payload.writestr("maven/org/example/tool/1/tool-1.jar", "patched jar")
            write_payload_version(assets, native)
            original = archive.read_bytes()
            home = root / "gradle"
            cache = home / "caches/modules-2/files-2.1/org.example/tool/1"
            for name, value in [
                ("tool-1.jar", "original jar"),
                ("tool-1.pom", "dependency metadata"),
                ("tool-1.module", '{"variants": []}'),
            ]:
                artifact = cache / name / name
                artifact.parent.mkdir(parents=True)
                artifact.write_text(value)

            output = root / "seeded"
            self.assertEqual(2, seed_payload(base, [home], output))

            self.assertEqual(original, archive.read_bytes())
            seeded = output / "assets/narutama-embedded"
            with zipfile.ZipFile(seeded / "payload.zip") as payload:
                self.assertEqual(b"patched jar", payload.read("maven/org/example/tool/1/tool-1.jar"))
                self.assertEqual(b"dependency metadata", payload.read("maven/org/example/tool/1/tool-1.pom"))
                self.assertEqual(b'{"variants": []}', payload.read("maven/org/example/tool/1/tool-1.module"))
                self.assertEqual(len(set(payload.namelist())), len(payload.namelist()))
            self.assertRegex((seeded / "version").read_text(), r"^[a-f0-9]{64}$")
            self.assertEqual(b"native", (output / "jniLibs/arm64-v8a/libgit.so").read_bytes())
            old_manifest = json.loads((assets / "manifest.json").read_text())
            new_manifest = json.loads((seeded / "manifest.json").read_text())
            self.assertEqual((seeded / "version").read_text(), new_manifest["payloadVersion"])
            self.assertNotEqual(old_manifest["payloadVersion"], new_manifest["payloadVersion"])
            old_components = {item["path"]: item["sha256"] for item in old_manifest["components"]}
            new_components = {item["path"]: item["sha256"] for item in new_manifest["components"]}
            self.assertEqual(old_components["jdk"], new_components["jdk"])
            self.assertEqual(old_components["bin"], new_components["bin"])
            self.assertNotEqual(old_components["maven"], new_components["maven"])


if __name__ == "__main__":
    unittest.main()
