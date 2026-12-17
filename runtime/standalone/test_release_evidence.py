import hashlib
from pathlib import Path
import tempfile
import unittest
import zipfile

from release_evidence import PAYLOAD_ENTRY, make_spdx


class ReleaseEvidenceTest(unittest.TestCase):
    def test_records_final_apk_and_nested_runtime_checksums(self):
        with tempfile.TemporaryDirectory() as folder:
            apk = Path(folder) / "narutama.apk"
            payload = Path(folder) / "payload.zip"
            with zipfile.ZipFile(payload, "w") as archive:
                archive.writestr("jdk/release", b'JAVA_VERSION="17"')
            with zipfile.ZipFile(apk, "w") as archive:
                archive.write(payload, PAYLOAD_ENTRY)
                archive.writestr("lib/arm64-v8a/libtest.so", b"fixture")
            digest, document = make_spdx(apk)

            self.assertEqual(hashlib.sha256(apk.read_bytes()).hexdigest(), digest)
            by_name = {file["fileName"]: file for file in document["files"]}
            nested = by_name[f"./{PAYLOAD_ENTRY}!/jdk/release"]
            self.assertEqual(hashlib.sha256(b'JAVA_VERSION="17"').hexdigest(), nested["checksums"][1]["checksumValue"])
            self.assertIn("./lib/arm64-v8a/libtest.so", by_name)
            self.assertEqual(len(by_name), len(document["relationships"]))
