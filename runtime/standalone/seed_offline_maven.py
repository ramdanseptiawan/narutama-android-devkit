#!/usr/bin/env python3
"""Add artifacts from fixture-only Gradle caches to a standalone payload."""

import argparse
import copy
import json
import shutil
import tempfile
import zipfile
from pathlib import Path, PurePosixPath

from package_dev_payload import write_payload_version


ASSETS = Path("assets/narutama-embedded")
NATIVE = Path("jniLibs/arm64-v8a")


def cache_artifacts(gradle_homes):
    artifacts = {}
    for home in gradle_homes:
        files = home / "caches/modules-2/files-2.1"
        if not files.is_dir():
            raise ValueError(f"No Gradle artifact cache in {home}")
        for artifact in sorted(files.glob("*/*/*/*/*")):
            if not artifact.is_file() or artifact.is_symlink():
                continue
            group, module, version, _, filename = artifact.relative_to(files).parts
            name = "/".join(["maven", *group.split("."), module, version, filename])
            existing = artifacts.setdefault(name, artifact)
            if existing.parent.name.lstrip("0") != artifact.parent.name.lstrip("0"):
                raise ValueError(f"Gradle caches disagree on the contents of {name}")
    if not artifacts:
        raise ValueError("No cached Maven artifacts found")
    return published_paths(artifacts)


def published_paths(artifacts):
    publications = {}
    for path, metadata in artifacts.items():
        if not path.endswith(".module"):
            continue
        directory = PurePosixPath(path).parent
        for variant in json.loads(metadata.read_text(encoding="utf-8")).get("variants", []):
            for file in variant.get("files", []):
                cached_name, url = file["name"], file["url"]
                published = PurePosixPath(url)
                if published.is_absolute() or ".." in published.parts or ":" in url or not published.name:
                    continue
                cached = str(directory / cached_name)
                artifact = artifacts.get(cached)
                # Gradle cache directory names may omit leading zeroes in the SHA-1.
                if artifact and (not file.get("sha1") or artifact.parent.name.lstrip("0") == file["sha1"].lstrip("0")):
                    publications.setdefault(cached, set()).add(str(directory / published))

    result = {}
    for name, artifact in artifacts.items():
        for path in publications.get(name, {name}):
            existing = result.setdefault(path, artifact)
            if existing.parent.name != artifact.parent.name:
                raise ValueError(f"Gradle module metadata assigns different files to {path}")
    return result


def seed_payload(base, gradle_homes, output):
    base = base.resolve()
    output = output.resolve()
    if output.exists() or output.is_relative_to(base):
        raise ValueError("Output must be a new directory outside the base payload")
    artifacts = cache_artifacts(gradle_homes)
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".maven-seed-", dir=output.parent) as temp:
        staged = Path(temp) / "payload"
        shutil.copytree(
            base,
            staged,
            ignore=lambda path, _: {"payload.zip", "version"} if Path(path) == base / ASSETS else set(),
        )
        with (
            zipfile.ZipFile(base / ASSETS / "payload.zip") as original,
            zipfile.ZipFile(staged / ASSETS / "payload.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=3) as seeded,
        ):
            seen = set()
            for entry in original.infolist():
                if entry.filename in seen:
                    raise ValueError(f"Duplicate payload entry: {entry.filename}")
                seen.add(entry.filename)
                with original.open(entry) as source, seeded.open(copy.copy(entry), "w") as destination:
                    shutil.copyfileobj(source, destination, length=1024 * 1024)
            missing = artifacts.keys() - seen
            for name in sorted(missing):
                seeded.write(artifacts[name], name)
        write_payload_version(staged / ASSETS, staged / NATIVE)
        staged.rename(output)
    return len(missing)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", type=Path, required=True)
    parser.add_argument("--gradle-user-home", action="append", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        count = seed_payload(args.base, args.gradle_user_home, args.output)
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        parser.exit(1, f"{error}\n")
    print(f"Added {count} Maven artifacts to {args.output}")


if __name__ == "__main__":
    main()
