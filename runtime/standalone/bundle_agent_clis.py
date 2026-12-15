#!/usr/bin/env python3
"""Add the three ARM64 AI CLIs to an existing Narutama standalone payload."""

import argparse
import hashlib
import io
import json
import mmap
import os
import shutil
import subprocess
import tarfile
import tempfile
import urllib.parse
import urllib.request
import zipfile
from pathlib import Path

from align_native_apk import verify_elf
from package_dev_payload import write_payload_version


HERE = Path(__file__).resolve().parent
ANTIGRAVITY = "https://github.com/wallentx/antigravity-cli-termux"
CODEX = "https://github.com/wallentx/codex-termux"
CLAUDE = "https://github.com/ferrumclaudepilgrim/claude-code-android"
ARTIFACTS = {
    "agy.tar.gz": (
        f"{ANTIGRAVITY}/releases/download/v1.5.29/antigravity-termux-standalone.tar.gz",
        "350dc84a72654bf22cf3c1448fb1c365c12017e0d127b008bb8cfd308c98b84c",
    ),
    "codex.tar.gz": (
        f"{CODEX}/releases/download/rust-v0.177.3-termux/codex-aarch64-linux-android.tar.gz",
        "450bbef834b6f196f9bd720b2335976e2b59173dbc1b92f53b1401ec9b524f0d",
    ),
    "claude": (
        "https://downloads.claude.ai/claude-code-releases/2.1.346/linux-arm64/claude",
        "da5e5a2b886c5d1322ceaeb7f187007f7fb43bed5420e570d8de7f136d2f9efb",
    ),
    "glibc.deb": (
        "https://packages-cf.termux.dev/apt/termux-glibc/pool/stable/g/glibc/glibc_2.44_aarch64.deb",
        "5392d254e84c436e96783bcb6ffffe429d6b24c7ad00490f23f06f66c4769fb6",
    ),
}
INVENTORY = {
    "ANTIGRAVITY": {"version": "1.5.29", "source": ANTIGRAVITY},
    "CODEX": {"version": "0.177.3", "source": CODEX},
    "CLAUDE_CODE": {"version": "2.1.346", "source": f"{CLAUDE}/tree/v2.9.5"},
    "OPENCODE": {"version": "0.15.0", "source": "https://github.com/opencode-ai/opencode"},
}
GLIBC_LIBRARIES = (
    "ld-linux-aarch64.so.1", "libc.so.6", "libdl.so.2", "libm.so.6",
    "libpthread.so.0", "libresolv.so.2", "librt.so.1",
)
GLIBC_ARCHIVE_ROOT = "./data/data/com.termux/files/usr/glibc/lib"


def sha256(path):
    with path.open("rb") as source:
        return hashlib.file_digest(source, "sha256").hexdigest()


def require_https(url):
    parsed = urllib.parse.urlsplit(url)
    if parsed.scheme != "https" or not parsed.hostname or parsed.username is not None:
        raise ValueError("Agent downloads require HTTPS without embedded credentials")


class HttpsRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        require_https(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def fetch(cache, filename):
    url, expected = ARTIFACTS[filename]
    require_https(url)
    path = cache / filename
    if path.is_file() and sha256(path) == expected:
        return path
    with tempfile.NamedTemporaryFile(dir=cache, delete=False) as transfer:
        tmp = Path(transfer.name)
    try:
        request = urllib.request.Request(url, headers={"User-Agent": "Narutama-standalone-packager"})
        opener = urllib.request.build_opener(HttpsRedirectHandler)
        with opener.open(request, timeout=60) as source, tmp.open("wb") as destination:
            shutil.copyfileobj(source, destination, 1024 * 1024)
        if sha256(tmp) != expected:
            raise ValueError(f"SHA-256 mismatch for {filename}")
        tmp.replace(path)
    finally:
        tmp.unlink(missing_ok=True)
    return path


def deb_data(path):
    with path.open("rb") as archive:
        if archive.read(8) != b"!<arch>\n":
            raise ValueError("Expected a Debian package")
        while header := archive.read(60):
            name = header[:16].decode("ascii").strip().rstrip("/")
            size = int(header[48:58].decode("ascii"))
            if name.startswith("data.tar"):
                return io.BytesIO(archive.read(size))
            archive.seek(size + size % 2, os.SEEK_CUR)
    raise ValueError("Missing data archive in Debian package")


def package(args, output):
    args.cache.mkdir(parents=True, exist_ok=True)
    artifacts = {name: fetch(args.cache, name) for name in ARTIFACTS}
    assets = output / "assets/narutama-embedded"
    base_assets = args.base / "assets/narutama-embedded"
    native = output / "jniLibs/arm64-v8a"
    assets.mkdir(parents=True)
    shutil.copytree(args.base / "jniLibs/arm64-v8a", native)
    mappings = (base_assets / "native.tsv").read_text(encoding="utf-8").splitlines()
    if any(row.split("\t")[1].startswith("agents/") for row in mappings):
        raise ValueError("Use a base payload without bundled AI CLIs")

    def map_native(file, destination):
        mappings.append(f"exec\t{destination}\t{file.name}")

    def add_native(stream, filename, destination):
        file = native / f"libnarutama_agent_{filename}.so"
        with file.open("xb") as target:
            shutil.copyfileobj(stream, target, 1024 * 1024)
        map_native(file, destination)
        return file

    def add_member(archive, entry, filename, destination):
        member = archive.getmember(entry)
        if not member.isfile():
            raise ValueError(f"Expected a regular file for {entry}")
        with archive.extractfile(member) as stream:
            return add_native(stream, filename, destination)

    launcher = native / "libnarutama_agent_launcher.so"
    subprocess.run([
        str(args.clang.resolve()), "--target=aarch64-linux-android31", "-O2", "-Wall", "-Wextra",
        "-Wl,-z,max-page-size=16384", "-o", str(launcher), str(HERE / "agent-launcher.c"),
    ], check=True)
    for command in ("agy", "claude", "codex"):
        map_native(launcher, f"bin/{command}")
    if getattr(args, "opencode_binary", None):
        with args.opencode_binary.open("rb") as stream:
            add_native(stream, "opencode_engine", "agents/opencode/opencode")
        map_native(launcher, "bin/opencode")

    with tarfile.open(artifacts["agy.tar.gz"]) as archive:
        add_member(archive, "agy.va39", "agy_engine", "agents/antigravity/agy.va39")
    with artifacts["claude"].open("rb") as stream:
        add_native(stream, "claude_engine", "agents/claude/claude")
    with tarfile.open(artifacts["codex.tar.gz"]) as archive:
        add_member(archive, "./bin/codex", "codex", "agents/codex/bin/codex")
        host = add_member(archive, "./bin/codex-code-mode-host", "codex_code_mode_host",
                          "agents/codex/bin/codex-code-mode-host")
        map_native(host, "bin/codex-code-mode-host")
        with archive.extractfile("./codex-package.json") as manifest:
            codex_manifest = manifest.read()

    with tarfile.open(fileobj=deb_data(artifacts["glibc.deb"])) as archive:
        for library in GLIBC_LIBRARIES:
            file = add_member(archive, f"{GLIBC_ARCHIVE_ROOT}/{library}",
                              f"glibc_{library}", f"agents/glibc/{library}")
            if library == "libc.so.6":
                content = file.read_bytes()
                # Keep the ELF layout intact while replacing Termux-only network config paths.
                paths = {
                    b"resolv.conf": b"/proc/self/fd/198",
                    b"nsswitch.conf": b"/proc/self/fd/199",
                    b"hosts": b"/system/etc/hosts",
                }
                for name, replacement in paths.items():
                    original = b"/data/data/com.termux/files/usr/glibc/etc/" + name + b"\0"
                    if content.count(original) != 1:
                        raise ValueError(f"The pinned glibc path has changed for {name!r}")
                    content = content.replace(original, replacement.ljust(len(original), b"\0"))
                file.write_bytes(content)

    for file in native.glob("libnarutama_agent_*.so"):
        with file.open("rb") as data, mmap.mmap(data.fileno(), 0, access=mmap.ACCESS_READ) as binary:
            verify_elf(binary)

    with zipfile.ZipFile(base_assets / "payload.zip") as original, zipfile.ZipFile(
        assets / "payload.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=3
    ) as payload:
        for entry in original.infolist():
            if entry.filename not in {"devkitd.py", "openai_agent.py"} and not entry.filename.startswith("python/"):
                with original.open(entry) as source, payload.open(entry, "w") as destination:
                    shutil.copyfileobj(source, destination, 1024 * 1024)
        payload.writestr("agents/glibc/nsswitch.conf", "hosts: files dns\n")
        payload.writestr("agents/codex/codex-package.json", codex_manifest)
        payload.writestr("agents/codex/codex-resources/", "")
        payload.writestr("agents/codex/codex-path/", "")
        payload.writestr("agents/inventory.json", json.dumps(INVENTORY))

    (assets / "native.tsv").write_text("\n".join(mappings) + "\n", encoding="utf-8")
    write_payload_version(assets, native)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", type=Path, required=True, help="Existing standalone payload directory.")
    parser.add_argument("--cache", type=Path, required=True, help="Directory for SHA-256 verified downloads.")
    parser.add_argument("--clang", type=Path, required=True, help="NDK clang executable.")
    parser.add_argument("--opencode-binary", type=Path, default=None, help="Optional verified ARM64 opencode ELF binary.")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    output = args.output.resolve()
    if output.exists() or output.is_relative_to(args.base.resolve()):
        parser.error("Choose a new output directory outside the base payload.")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".agent-payload-", dir=output.parent) as directory:
        staging = Path(directory) / "payload"
        package(args, staging)
        staging.rename(output)
    print(output)


if __name__ == "__main__":
    main()
