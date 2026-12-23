import hashlib
from pathlib import Path
import tempfile
import unittest
import zipfile

from release_evidence import PAYLOAD_ENTRY, check_preview_inventory, make_spdx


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

    def test_preview_rejects_native_and_embedded_agents(self):
        for path in (
            "./lib/arm64-v8a/libnarutama_agent_codex.so",
            f"./{PAYLOAD_ENTRY}!/bin/claude",
            f"./{PAYLOAD_ENTRY}!/agents/inventory.json",
        ):
            with self.subTest(path=path), self.assertRaisesRegex(ValueError, "Optional AI CLI"):
                check_preview_inventory({"files": [{"fileName": path}]})

    def test_preview_accepts_jdk_management_agent(self):
        check_preview_inventory({"files": [{"fileName": "./lib/arm64-v8a/libnarutama_jdk_libmanagement_agent.so"}]})
