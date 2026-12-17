#!/usr/bin/env python3
"""Stage the ARM64 development payload from locally tested tools and a connected Android device."""

import argparse
import hashlib
import json
import re
import shutil
import subprocess
import tarfile
import tempfile
import zipfile
from pathlib import Path


SYSTEM_LIBRARIES = {
    "libandroid.so", "libc.so", "libdl.so", "liblog.so", "libm.so",
    "libz.so", "libGLESv2.so", "libEGL.so", "libvulkan.so",
}


def write_payload_version(assets, native):
    archive_path = assets / "payload.zip"
    mappings_path = assets / "native.tsv"
    digest = hashlib.sha256()
    artifact_hashes = {}
    for path in [archive_path, mappings_path, *sorted(native.glob("*.so"))]:
        with path.open("rb") as stream:
            checksum = hashlib.file_digest(stream, "sha256")
        digest.update(checksum.digest())
        artifact_hashes[path.name] = checksum.hexdigest()

    components = {}
    def record(path, checksum):
        parts = path.split("/")
        group = "/".join(parts[:2]) if parts[0] in {"jdks", "agents"} else parts[0]
        components.setdefault(group, {})[path] = checksum

    with zipfile.ZipFile(archive_path) as archive:
        for entry in archive.infolist():
            if not entry.is_dir():
                with archive.open(entry) as stream:
                    record(entry.filename, hashlib.file_digest(stream, "sha256").hexdigest())

    for line in mappings_path.read_text(encoding="utf-8").splitlines():
        _, destination, filename = line.split("\t")
        record(destination, artifact_hashes[filename])

    manifest = {
        "schemaVersion": 1,
        "payloadVersion": digest.hexdigest(),
        "abi": "arm64-v8a",
        "artifacts": artifact_hashes,
        "components": [
            {
                "path": group,
                "fileCount": len(files),
                "sha256": hashlib.sha256(json.dumps(files, sort_keys=True).encode("utf-8")).hexdigest(),
            }
            for group, files in sorted(components.items())
        ],
    }
    (assets / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    (assets / "version").write_text(digest.hexdigest(), encoding="ascii")


def package(args):
    out = args.output.resolve()
    out.mkdir(parents=True, exist_ok=False)
    assets = out / "assets/narutama-embedded"
    native = out / "jniLibs/arm64-v8a"
    assets.mkdir(parents=True)
    shutil.copytree(args.verified_toolchain / "jniLibs/arm64-v8a", native)
    data = args.verified_toolchain / "assets"
    mappings = []
    needed = set()
    adb = [str(args.adb), "-s", args.device, "exec-out", "run-as", "com.termux"]

    def install_native(binary, destination, kind, filename=None):
        if binary[:4] != b"\x7fELF":
            raise ValueError(f"Expected ELF input for {destination}")
        name = filename or f"libnarutama_embedded_{len(mappings):04d}.so"
        file = native / name
        file.write_bytes(binary)
        mappings.append((kind, destination, name))
        dump = subprocess.check_output([str(args.readelf), "-d", str(file)], text=True)
        needed.update(re.findall(r"\(NEEDED\).*\[([A-Za-z0-9_.+-]+)\]", dump))
        return name

    def read_termux(relative):
        return subprocess.check_output([*adb, "/system/bin/cat", f"files/usr/{relative}"])

    def add_archive(payload, source, prefix):
        with zipfile.ZipFile(source) as archive:
            for info in archive.infolist():
                if not info.is_dir():
                    payload.writestr(f"{prefix}/{info.filename}", archive.read(info))

    with zipfile.ZipFile(assets / "payload.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=3) as payload:
        add_archive(payload, data / "runtime-data.zip", "jdk")
        add_archive(payload, data / "gradle-data.zip", "gradle")
        add_archive(payload, data / "sdk-data.zip", "sdk")
        maven_archive = data / "android-maven-data.zip"
        if args.seed_maven and maven_archive.is_file():
            add_archive(payload, maven_archive, "maven")
        maven_init = Path(__file__).resolve().parents[2] / "core/runtime-termux/src/main/resources/narutama/offline-maven.gradle"
        payload.write(maven_init, "gradle-support/offline-maven.gradle")
        if args.sqlite_jdbc_android:
            install_native(args.sqlite_jdbc_android.read_bytes(), "gradle-support/libsqlitejdbc.so", "file",
                           "libnarutama_sqlite_jdbc.so")
            payload.write(Path(__file__).with_name("android-sqlite.gradle"), "gradle-support/android-sqlite.gradle")
            payload.write(args.sqlite_jdbc_android.with_name("LICENSE"), "gradle-support/sqlite-jdbc-LICENSE")
        payload.writestr("ca-certificates.crt", read_termux("etc/tls/cert.pem"))
        if args.java_trust_store:
            payload.write(args.java_trust_store, "jdk/lib/security/cacerts")

        for line in (data / "runtime-native.tsv").read_text(encoding="utf-8").splitlines():
            dest, file = line.split("\t", 1)
            mappings.append(("file", f"jdk/{dest}", file))
        for command in ("java", "javac", "javadoc", "jar", "jarsigner", "javap", "jdeps", "keytool", "jlink", "jmod"):
            mappings.append(("exec", f"jdk/bin/{command}", "libnarutama_jvm_runner.so"))
        for toolchain in args.additional_jdk:
            extra_data = toolchain / "assets"
            with zipfile.ZipFile(extra_data / "runtime-data.zip") as archive:
                release = archive.read("release").decode("utf-8")
            match = re.search(r'^JAVA_VERSION="?(\d+)', release, re.MULTILINE)
            if not match or int(match[1]) < 17:
                raise ValueError(f"Expected a verified JDK 17 or newer in {toolchain}")
            prefix = f"jdks/{match[1]}"
            if any(destination.startswith(f"{prefix}/") for _, destination, _ in mappings):
                raise ValueError(f"Duplicate bundled JDK version {match[1]}")
            add_archive(payload, extra_data / "runtime-data.zip", prefix)
            for line in (extra_data / "runtime-native.tsv").read_text(encoding="utf-8").splitlines():
                dest, file = line.split("\t", 1)
                install_native((toolchain / "jniLibs/arm64-v8a" / file).read_bytes(), f"{prefix}/{dest}", "file")
            for command in ("java", "javac", "javadoc", "jar", "jarsigner", "javap", "jdeps", "keytool", "jlink", "jmod"):
                mappings.append(("exec", f"{prefix}/bin/{command}", "libnarutama_jvm_runner.so"))
        for command in ("aapt", "aapt2", "aidl", "dexdump", "split-select", "zipalign"):
            file = ("libnarutama_aapt2.so" if command == "aapt2" else
                    f"libnarutama_tool_{command.replace('-', '_')}.so")
            mappings.append(("exec", f"sdk/build-tools/36.0.0/{command}", file))
        mappings.append(("exec", "bin/aapt2", "libnarutama_aapt2.so"))

        for tool in ("bash", "git", "openssl"):
            install_native(read_termux(f"bin/{tool}"), f"bin/{tool}", "exec")
        helper = install_native(read_termux("libexec/git-core/git-remote-https"),
                                "git/libexec/git-remote-https", "exec")
        mappings.append(("exec", "git/libexec/git-remote-http", helper))

        # Bundle essential ARM64 CLI userland for AI coding agents (RT-03 / ADR-015).
        # Legacy CPython 3.14 & devkitd.py are intentionally excluded (RT-01).
        for optional_tool in ("rg", "fd", "jq", "patch", "diff", "curl", "ssh", "ssh-keygen"):
            try:
                raw_tool = read_termux(f"bin/{optional_tool}")
                if raw_tool[:4] == b"\x7fELF":
                    install_native(raw_tool, f"bin/{optional_tool}", "exec")
            except subprocess.CalledProcessError:
                pass

    packaged = SYSTEM_LIBRARIES | {"libc++_shared.so"} | {Path(destination).name for _, destination, _ in mappings}
    while missing := sorted(needed - packaged):
        for library in missing:
            install_native(read_termux(f"lib/{library}"), f"lib/{library}", "file")
            packaged.add(library)

    if args.native_overrides:
        for replacement in sorted(args.native_overrides.glob("*.so")):
            target = native / replacement.name
            if not target.is_file():
                raise ValueError(f"Unknown native runtime filename {replacement.name}")
            shutil.copyfile(replacement, target)

    (assets / "native.tsv").write_text("".join("\t".join(row) + "\n" for row in mappings), encoding="utf-8")
    write_payload_version(assets, native)
    print(out)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", required=True, type=Path)
    parser.add_argument("--device", required=True)
    parser.add_argument("--readelf", required=True, type=Path)
    parser.add_argument("--verified-toolchain", required=True, type=Path)
    parser.add_argument("--additional-jdk", action="append", type=Path, default=[],
                        help="Another verified ARM64 JDK payload directory. Can be supplied multiple times.")
    parser.add_argument("--sqlite-jdbc-android", type=Path,
                        help="Verified Android ARM64 libsqlitejdbc.so for SQLite JDBC 3.36.0, with its LICENSE beside it.")
    parser.add_argument("--java-trust-store", type=Path)
    parser.add_argument("--native-overrides", type=Path, help="Validated replacement ELF files named as they are in the APK.")
    parser.add_argument("--seed-maven", action=argparse.BooleanOptionalAction, default=True,
                        help="Pre-seed local offline Maven repository when android-maven-data.zip is present (default: enabled).")
    parser.add_argument("--output", required=True, type=Path)
    package(parser.parse_args())


if __name__ == "__main__":
    main()
