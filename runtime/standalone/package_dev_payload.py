#!/usr/bin/env python3
"""Stage the ARM64 development payload from locally tested tools and a connected Android device."""

import argparse
import hashlib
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
    digest = hashlib.sha256()
    for path in [assets / "payload.zip", assets / "native.tsv", *sorted(native.glob("*.so"))]:
        with path.open("rb") as stream:
            digest.update(hashlib.file_digest(stream, "sha256").digest())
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
        payload.write(Path(__file__).resolve().parents[1] / "bridge/devkitd.py", "devkitd.py")
        payload.write(Path(__file__).resolve().parents[1] / "bridge/openai_agent.py", "openai_agent.py")
        payload.write(Path(__file__).with_name("offline-maven.gradle"), "gradle-support/offline-maven.gradle")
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
        for command in ("java", "javac", "keytool", "jlink", "jmod"):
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
            for command in ("java", "javac", "keytool", "jlink", "jmod"):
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
        install_native(read_termux("bin/python3.14"), "bin/python3", "exec", "libnarutama_python.so")

        with tempfile.TemporaryFile() as python_stdlib:
            subprocess.run([*adb, "/system/bin/tar", "-czf", "-", "-C", "files/usr/lib", "python3.14"],
                           stdout=python_stdlib, check=True)
            python_stdlib.seek(0)
            with tarfile.open(fileobj=python_stdlib, mode="r:gz") as archive:
                for member in archive:
                    parts = Path(member.name).parts
                    if (not member.isfile() or "site-packages" in parts or "__pycache__" in parts
                            or ".." in parts or Path(member.name).is_absolute()):
                        continue
                    with archive.extractfile(member) as stream:
                        raw = stream.read()
                    destination = f"python/lib/{member.name}"
                    if raw[:6] == b"\x7fELF\x02\x01" and int.from_bytes(raw[16:18], "little") in (2, 3):
                        install_native(raw, destination, "file")
                    else:
                        payload.writestr(destination, raw)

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
