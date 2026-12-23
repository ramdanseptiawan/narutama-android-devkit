#!/usr/bin/env python3
"""Verify a standalone APK and generate its SHA-256 and file-level SPDX 2.3 inventory."""

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

from align_native_apk import verify as verify_native_alignment
from strip_agent_clis import is_agent_path


PAYLOAD_ENTRY = "assets/narutama-embedded/payload.zip"


def checksums(stream, copy=None):
    sha1 = hashlib.sha1(usedforsecurity=False)
    sha256 = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b""):
        sha1.update(block)
        sha256.update(block)
        if copy is not None:
            copy.write(block)
    return [
        {"algorithm": "SHA1", "checksumValue": sha1.hexdigest()},
        {"algorithm": "SHA256", "checksumValue": sha256.hexdigest()},
    ]


def files_in(archive, prefix="./"):
    entries = sorted(archive.infolist(), key=lambda entry: entry.filename)
    paths = set()
    for entry in entries:
        if entry.is_dir():
            continue
        if entry.filename in paths:
            raise ValueError(f"Duplicate archive entry: {prefix}{entry.filename}")
        paths.add(entry.filename)
        name = prefix + entry.filename
        with archive.open(entry) as stream:
            if prefix == "./" and entry.filename == PAYLOAD_ENTRY:
                with tempfile.TemporaryFile() as payload:
                    yield name, checksums(stream, copy=payload)
                    with zipfile.ZipFile(payload) as nested:
                        yield from files_in(nested, prefix=f"{name}!/")
            else:
                yield name, checksums(stream)


def make_spdx(apk):
    with apk.open("rb") as stream:
        apk_checksums = checksums(stream)
    with zipfile.ZipFile(apk) as archive:
        files = [
            {
                "fileName": name,
                "SPDXID": f"SPDXRef-File-{index}",
                "checksums": hashes,
                "licenseConcluded": "NOASSERTION",
                "licenseInfoInFiles": ["NOASSERTION"],
                "copyrightText": "NOASSERTION",
            }
            for index, (name, hashes) in enumerate(files_in(archive), start=1)
        ]
    sha1_values = sorted(file["checksums"][0]["checksumValue"] for file in files)
    verification_code = hashlib.sha1("".join(sha1_values).encode("ascii"), usedforsecurity=False)
    digest = apk_checksums[1]["checksumValue"]
    package_id = "SPDXRef-StandaloneAPK"
    return digest, {
        "spdxVersion": "SPDX-2.3",
        "dataLicense": "CC0-1.0",
        "SPDXID": "SPDXRef-DOCUMENT",
        "name": apk.name,
        "documentNamespace": f"https://github.com/ramdanseptiawan/narutama-android-devkit/spdx/{digest}",
        "creationInfo": {
            "created": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "creators": ["Tool: Narutama-Release-Evidence"],
        },
        "documentDescribes": [package_id],
        "packages": [{
            "SPDXID": package_id,
            "name": "Narutama Android DevKit Standalone APK",
            "packageFileName": apk.name,
            "downloadLocation": "NOASSERTION",
            "filesAnalyzed": True,
            "packageVerificationCode": {"packageVerificationCodeValue": verification_code.hexdigest()},
            "checksums": apk_checksums,
            "licenseConcluded": "NOASSERTION",
            "licenseDeclared": "NOASSERTION",
            "licenseInfoFromFiles": ["NOASSERTION"],
            "copyrightText": "NOASSERTION",
        }],
        "files": files,
        "relationships": [
            {"spdxElementId": package_id, "relationshipType": "CONTAINS", "relatedSpdxElement": file["SPDXID"]}
            for file in files
        ],
    }


def check_preview_inventory(document):
    """Reject known optional CLI files before issuing base preview evidence."""
    prefix = f"./{PAYLOAD_ENTRY}!/"
    for item in document["files"]:
        path = item["fileName"]
        if path.startswith("./lib/arm64-v8a/libnarutama_agent_") or (
            path.startswith(prefix) and is_agent_path(path.removeprefix(prefix))
        ):
            raise ValueError(f"Optional AI CLI in base preview: {path}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--build-tools", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path, help="New directory for release evidence.")
    parser.add_argument("--base-preview", action="store_true", help="Reject known bundled AI CLI files.")
    args = parser.parse_args()

    verify_native_alignment(args.apk)
    with zipfile.ZipFile(args.apk) as archive:
        if PAYLOAD_ENTRY not in archive.namelist():
            parser.error("APK is missing its standalone runtime payload.")
    tool_suffix = ".bat" if os.name == "nt" else ""
    subprocess.run(
        [str(args.build_tools.resolve() / f"apksigner{tool_suffix}"), "verify", "--print-certs", str(args.apk)],
        check=True,
    )
    digest, document = make_spdx(args.apk)
    if args.base_preview:
        check_preview_inventory(document)
    args.output.mkdir(parents=True, exist_ok=False)
    (args.output / "SHA256SUMS").write_text(f"{digest}  {args.apk.name}\n", encoding="utf-8")
    (args.output / f"{args.apk.name}.spdx.json").write_text(json.dumps(document, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
