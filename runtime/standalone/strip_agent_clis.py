#!/usr/bin/env python3
"""Copy a standalone payload without the optional provider-native AI CLIs."""

import argparse
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from package_dev_payload import write_payload_version


ASSET_DIR = Path("assets/narutama-embedded")
NATIVE_DIR = Path("jniLibs/arm64-v8a")
AGENT_COMMANDS = {"bin/agy", "bin/claude", "bin/codex", "bin/codex-code-mode-host", "bin/opencode"}


def is_agent_path(path):
    return path in AGENT_COMMANDS or path.startswith("agents/")


def strip_agents(base, output):
    assets = output / ASSET_DIR
    native = output / NATIVE_DIR
    assets.mkdir(parents=True)
    native.mkdir(parents=True)

    mappings = []
    for line in (base / ASSET_DIR / "native.tsv").read_text(encoding="utf-8").splitlines():
        _, path, library = line.split("\t")
        if is_agent_path(path):
            continue
        if library.startswith("libnarutama_agent_"):
            raise ValueError(f"Agent library is mapped to an unexpected path: {path}")
        mappings.append(line)
    (assets / "native.tsv").write_text("\n".join(mappings) + "\n", encoding="utf-8")

    for library in (base / NATIVE_DIR).glob("*.so"):
        if not library.name.startswith("libnarutama_agent_"):
            shutil.copy2(library, native / library.name)

    with ZipFile(base / ASSET_DIR / "payload.zip") as source, ZipFile(assets / "payload.zip", "w") as target:
        for entry in source.infolist():
            if not is_agent_path(entry.filename):
                with source.open(entry) as original, target.open(entry, "w") as staged:
                    shutil.copyfileobj(original, staged, 1024 * 1024)

    write_payload_version(assets, native)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    base = args.base.resolve()
    output = args.output.resolve()
    if output.exists() or output.is_relative_to(base):
        parser.error("Choose a new output directory outside the base payload.")
    output.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix=".core-payload-", dir=output.parent) as temporary:
        staged = Path(temporary) / "payload"
        strip_agents(base, staged)
        staged.rename(output)
    print(output)


if __name__ == "__main__":
    main()
