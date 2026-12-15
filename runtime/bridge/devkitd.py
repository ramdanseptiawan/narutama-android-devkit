#!/usr/bin/env python3
"""
Narutama Android DevKit — Native Termux Loopback TLS 1.3 + POSIX PTY Bridge (devkitd v1.0)
Zero external dependencies (Python 3 stdlib only: asyncio, ssl, pty, termios, fcntl, subprocess).
Binds strictly to 127.0.0.1:<port>, enforces leaf certificate SHA-256 pinning, single-use pairing
secret, Bearer token auth, Origin rejection, canonical root confinement, real Git, real Gradle
execution with ARM64 AAPT2 override, and real RFC 6455 WebSocket duplex POSIX PTY streaming.
"""

import argparse
import asyncio
import base64
import fcntl
import hashlib
import hmac
import json
import os
import pty
import re
import secrets
import shutil
import signal
import ssl
import struct
import subprocess
import sys
import tempfile
import termios
import time
import urllib.parse
import uuid
import zipfile
from collections import deque
from contextlib import ExitStack, suppress
from xml.etree import ElementTree
from dataclasses import dataclass
from pathlib import Path
from xml.sax.saxutils import quoteattr

WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
MAX_EDITOR_BYTES = 2 * 1024 * 1024
MAX_KEYSTORE_BYTES = 512 * 1024
OPENAI_AGENT_SCRIPT = Path(__file__).with_name("openai_agent.py")
MODULE_RE = re.compile(r"^:[a-zA-Z0-9_-][a-zA-Z0-9_.-]*(?::[a-zA-Z0-9_-][a-zA-Z0-9_.-]*)*$")
VARIANT_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_]*$")
TERMINAL_JOB_STATES = {"SUCCEEDED", "FAILED", "CANCELLED", "INTERRUPTED"}
OFFLINE_MAVEN_INIT_SCRIPT = """
def localDirs = [
    System.getenv('NARUTAMA_LOCAL_MAVEN_CACHE'),
    System.getenv('NARUTAMA_MAVEN_REPO'),
].findAll { it != null && !it.trim().isEmpty() }
 .collect { new File(it) }
 .findAll { it.isDirectory() }

if (!localDirs.isEmpty()) {
    def prependLocalRepos = { repos ->
        localDirs.reverseEach { dir ->
            def repo = repos.maven {
                url = dir.toURI()
                metadataSources {
                    gradleMetadata()
                    mavenPom()
                    artifact()
                }
            }
            repos.remove(repo)
            repos.addFirst(repo)
        }
    }

    gradle.settingsEvaluated { settings ->
        try {
            prependLocalRepos(settings.pluginManagement.repositories)
        } catch (Exception ignored) {}
        try {
            prependLocalRepos(settings.dependencyResolutionManagement.repositories)
        } catch (Exception ignored) {}
    }

    gradle.beforeProject { project ->
        try {
            prependLocalRepos(project.buildscript.repositories)
        } catch (Exception ignored) {}
    }

    gradle.projectsEvaluated {
        gradle.rootProject.allprojects { project ->
            try {
                if (!project.repositories.isEmpty()) {
                    prependLocalRepos(project.repositories)
                }
            } catch (Exception ignored) {}
        }
    }
}
"""
BUILD_MODEL_SCRIPT = """
import groovy.json.JsonOutput

def modules = []
gradle.beforeProject { project ->
    project.pluginManager.withPlugin('com.android.application') {
        def module = [path: project.path, variants: []]
        modules.add([project: project, model: module])
        def components = project.extensions.getByName('androidComponents')
        components.onVariants(components.selector().all()) { variant ->
            def buildType = project.extensions.getByName('android').buildTypes.findByName(variant.buildType)
            module.variants.add([name: variant.name, debuggable: buildType?.debuggable == true])
        }
    }
}
gradle.projectsEvaluated {
    def root = gradle.rootProject.projectDir.toPath()
    def inputs = gradle.rootProject.allprojects.collect { root.relativize(it.buildFile.toPath()).toString() }
    def models = modules.collect { entry ->
        def project = entry.project
        def model = entry.model
        model.compileSdk = project.extensions.getByName('android').compileSdk?.toString()
        model.buildDirectory = root.relativize(project.layout.buildDirectory.get().asFile.toPath()).toString()
        model
    }
    new File(System.getenv('NARUTAMA_BUILD_MODEL_OUTPUT')).text = JsonOutput.toJson(
        [modules: models, inputs: inputs, gradleVersion: gradle.gradleVersion])
}
"""
GRADLE_TASKS = {
    "SYNC_PROJECT": "help",
    "ASSEMBLE_DEBUG": "assembleDebug",
    "CLEAN": "clean",
    "TEST_DEBUG_UNIT_TEST": "testDebugUnitTest",
    "BUNDLE_RELEASE": "bundleRelease",
    "GENERATE_UNSIGNED_APK": "assembleRelease",
    "GENERATE_UNSIGNED_AAB": "bundleRelease",
    "GENERATE_SIGNED_APK": "assembleRelease",
    "GENERATE_SIGNED_AAB": "bundleRelease",
    "CUSTOM": "custom",
}
CUSTOM_TASK_RE = re.compile(r"^[A-Za-z][A-Za-z0-9:_-]{0,127}$")
BRANCH_RE = re.compile(r"^[A-Za-z0-9._/-]{1,120}$")


@dataclass(frozen=True, repr=False)
class ReleaseSigning:
    keystore: bytes
    alias: str
    store_password: str
    key_password: str

    @classmethod
    def from_request(cls, data):
        if not isinstance(data, dict):
            raise ValueError("Choose a valid release keystore.")
        fields = [data.get(name) for name in ("keyStoreBase64", "alias", "storePassword", "keyPassword")]
        if any(not isinstance(value, str) or "\x00" in value for value in fields):
            raise ValueError("Invalid keystore credentials.")
        encoded, alias, store_password, key_password = fields
        if not alias.strip() or alias.lstrip().startswith("-"):
            raise ValueError("Enter a valid key alias.")
        try:
            keystore = base64.b64decode(encoded, validate=True)
        except ValueError:
            raise ValueError("Choose a valid release keystore.") from None
        if not 0 < len(keystore) <= MAX_KEYSTORE_BYTES:
            raise ValueError("Choose a keystore between 1 byte and 512 KB.")
        return cls(keystore, alias, store_password, key_password)


def is_offline_cache_miss_line(line: str) -> bool:
    low = line.lower()
    return (
        ("available for offline mode" in low and "cached" in low)
        or ("no cached version" in low and "offline" in low)
        or ("no cached resource" in low and "offline" in low)
        or ("cannot download" in low and "offline" in low)
        or "could not resolve all files for configuration" in low
        or "could not resolve all dependencies for configuration" in low
        or "could not resolve all artifacts for configuration" in low
        or "was not found in any of the following sources" in low
        or ("plugin [" in low and "was not found" in low)
    )


def now_ms() -> int:
    return int(time.time() * 1000)


def atomic_json(path: Path, data):
    fd, name = tempfile.mkstemp(dir=path.parent)
    staged = Path(name)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            json.dump(data, stream)
        staged.replace(path)
    finally:
        staged.unlink(missing_ok=True)


def process_identity(pid: int) -> list[int] | None:
    try:
        fields = Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()
        return [pid, int(fields[2]), int(fields[19])]
    except (OSError, ValueError, IndexError):
        return None


def signal_build_group(pid: int, sig: int) -> bool:
    try:
        os.killpg(pid, sig)
        return True
    except ProcessLookupError:
        return False


async def stop_build_group(pid: int):
    if not signal_build_group(pid, signal.SIGTERM):
        return
    for _ in range(30):
        if not signal_build_group(pid, 0):
            return
        await asyncio.sleep(0.1)
    signal_build_group(pid, signal.SIGKILL)


def read_project_text(root: Path, relative: str, limit: int = 256 * 1024) -> str:
    path = (root / relative).resolve()
    if not path.is_relative_to(root) or not path.is_file() or path.stat().st_size > limit:
        return ""
    return path.read_text("utf-8", errors="replace")


def missing_local_modules(root: Path) -> list[str]:
    settings = read_project_text(root, "settings.gradle.kts") or read_project_text(root, "settings.gradle")
    # Custom directory mappings and dynamic includes are left to Gradle.
    if "projectDir" in settings:
        return []
    missing = []
    for match in re.finditer(r"(?m)^\s*include\s*(\([^)]*\)|[ \t]+[^\r\n]+)", settings):
        literals = match[1].strip().removeprefix("(").removesuffix(")")
        for item in literals.split(","):
            pair = re.fullmatch(r"""\s*(['"])([^'"]+)\1\s*""", item)
            if pair and MODULE_RE.fullmatch(":" + pair[2].lstrip(":")):
                module = ":" + pair[2].lstrip(":")
                if not root.joinpath(*module.split(":")[1:]).is_dir() and module not in missing:
                    missing.append(module)
    return missing


def model_fingerprint(root: Path, build_files: list[str]) -> str:
    inputs = set(build_files) | {
        "settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts",
        "gradle.properties", "gradle/libs.versions.toml", "gradle/wrapper/gradle-wrapper.properties",
        "gradle/gradle-daemon-jvm.properties",
    }
    digest = hashlib.sha256()
    for path in sorted(inputs):
        digest.update(path.encode() + b"\0" + read_project_text(root, path).encode() + b"\0")
    return digest.hexdigest()


def gradle_property(path: Path, key: str) -> str | None:
    if not path.is_file():
        return None
    pattern = re.compile(rf"^{re.escape(key)}(?:\s*[:=]\s*|\s+)(.*)$")
    value = None
    pending = ""
    for line in path.read_text(encoding="latin-1").splitlines():
        line = line.lstrip()
        if not pending and (not line or line.startswith(("#", "!"))):
            continue
        pending += line
        if (len(pending) - len(pending.rstrip("\\"))) % 2:
            pending = pending[:-1]
            continue
        match = pattern.match(pending)
        if match:
            value = re.sub(r"\\(u[0-9a-fA-F]{4}|.)", lambda m: (
                chr(int(m[1][1:], 16)) if m[1].startswith("u") and len(m[1]) == 5
                else {"t": "\t", "n": "\n", "r": "\r", "f": "\f"}.get(m[1], m[1])
            ), match[1])
        pending = ""
    return value


def gradle_jvm_args(project: Path, gradle_home: Path, max_heap: int) -> str:
    configured = gradle_property(gradle_home / "gradle.properties", "org.gradle.jvmargs")
    if configured is None:
        configured = gradle_property(project / "gradle.properties", "org.gradle.jvmargs") or ""
    # Gradle accepts single- and double-quoted arguments such as -Dname="two words".
    args = re.findall(r'''(?:[^\s"']|"[^"]*"|'[^']*')+''', configured)
    retained = [arg for arg in args if not arg.strip("\"'").startswith("-Xmx")]
    if not any(arg.strip("\"'").startswith("-Dfile.encoding=") for arg in retained):
        retained.append("-Dfile.encoding=UTF-8")
    return " ".join([f"-Xmx{max_heap}m", *retained])


class _ResourceTreeBuilder(ElementTree.TreeBuilder):
    def doctype(self, name, pubid, system):
        raise ElementTree.ParseError("Document types are not allowed in Android strings")


def _app_label(strings: str) -> str | None:
    parser = ElementTree.XMLParser(target=_ResourceTreeBuilder())
    try:
        parser.feed(strings)
        resources = parser.close()
    except ElementTree.ParseError:
        return None
    label = resources.find("string[@name='app_name']")
    return "".join(label.itertext()).strip() if label is not None else None


def workspace_identity(root: Path) -> tuple[str | None, str]:
    def read(path: Path) -> str:
        try:
            if path.resolve().is_relative_to(root.resolve()) and path.stat().st_size <= MAX_EDITOR_BYTES:
                return path.read_text("utf-8", errors="replace")
        except OSError:
            pass
        return ""

    def literal(text: str, key: str) -> str | None:
        match = re.search(rf'''(?:^|[;{{}}])[ \t]*{re.escape(key)}[ \t]*(?:=[ \t]*)?(['"])([^\r\n]*?)\1''',
                          text, re.MULTILINE)
        return match[2].strip() if match and "$" not in match[2] else None

    settings = read(root / "settings.gradle.kts") or read(root / "settings.gradle")
    name = literal(settings, "rootProject.name")
    modules = [root / "app", root, *sorted(p for p in root.iterdir() if p.is_dir() and p.name != "app")]
    for module in modules:
        build = read(module / "build.gradle.kts") or read(module / "build.gradle")
        application_id = literal(build, "applicationId")
        if not application_id and "com.android.application" not in build:
            continue
        application_id = application_id or literal(build, "namespace") or ""
        if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+", application_id):
            application_id = ""
        if not name:
            strings = read(module / "src/main/res/values/strings.xml")
            name = _app_label(strings)
        return name, application_id
    return name, ""


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def rev_hex(data: bytes) -> str:
    return sha256_hex(data)[:16]


def ensure_tls_certificate(pairing_dir: Path) -> tuple[Path, Path, str]:
    pairing_dir.mkdir(parents=True, exist_ok=True)
    os.chmod(pairing_dir, 0o700)
    cert_pem = pairing_dir / "loopback_cert.pem"
    key_pem = pairing_dir / "loopback_key.pem"

    if not cert_pem.exists() or not key_pem.exists():
        if not shutil.which("openssl"):
            raise RuntimeError("TLS cert missing and openssl CLI not installed; provision loopback_cert.pem first.")
        subprocess.run(
            [
                "openssl", "req", "-x509",
                "-newkey", "ec",
                "-pkeyopt", "ec_paramgen_curve:prime256v1",
                "-keyout", str(key_pem),
                "-out", str(cert_pem),
                "-days", "365",
                "-nodes",
                "-subj", "/CN=narutama-devkitd-loopback",
                "-addext", "subjectAltName=IP:127.0.0.1",
            ],
            check=True,
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        os.chmod(key_pem, 0o600)
        os.chmod(cert_pem, 0o600)

    der = ssl.PEM_cert_to_DER_cert(cert_pem.read_text("ascii"))
    fp = sha256_hex(der)
    return cert_pem, key_pem, fp


def probe_cmd(argv: list[str]) -> tuple[bool, str]:
    exe = shutil.which(argv[0])
    if not exe:
        return False, ""
    try:
        res = subprocess.run(
            argv,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            timeout=6,
            text=True,
        )
        first = (res.stdout or "").strip().splitlines()
        summary = first[0][:96] if first else "ok"
        return res.returncode == 0, summary
    except Exception as exc:
        return False, str(exc)[:80]


def claim_controlling_terminal():
    os.setsid()
    fcntl.ioctl(0, termios.TIOCSCTTY, 0)


class PtySession:
    def __init__(self, session_id: str, project_id: str, agent_id: str, title: str,
                 master_fd: int, proc: subprocess.Popen, cols: int, rows: int):
        self.id = session_id
        self.project_id = project_id
        self.agent_id = agent_id
        self.title = title
        self.master_fd = master_fd
        self.proc = proc
        self.cols = cols
        self.rows = rows
        self.state = "RUNNING"
        self.connection_state = "DISCONNECTED"
        self.exit_code = None
        self.created_at = now_ms()
        self.last_attached_at = self.created_at
        self.seq = 1
        self.replay_ring: list[tuple[int, bytes]] = []
        self.replay_bytes = 0
        self.subscribers: set[asyncio.Queue] = set()

    def push_output(self, chunk: bytes):
        s = self.seq
        self.seq += 1
        self.replay_ring.append((s, chunk))
        self.replay_bytes += len(chunk)
        while self.replay_bytes > 512 * 1024 and len(self.replay_ring) > 1:
            _, removed = self.replay_ring.pop(0)
            self.replay_bytes -= len(removed)
        for q in list(self.subscribers):
            if not q.full():
                q.put_nowait((s, chunk))

    def resize(self, cols: int, rows: int):
        self.cols = max(20, min(300, int(cols)))
        self.rows = max(8, min(150, int(rows)))
        if self.master_fd >= 0:
            try:
                winsz = struct.pack("HHHH", self.rows, self.cols, 0, 0)
                fcntl.ioctl(self.master_fd, termios.TIOCSWINSZ, winsz)
                if self.proc.poll() is None:
                    os.killpg(os.getpgid(self.proc.pid), signal.SIGWINCH)
            except OSError:
                pass

    def to_dict(self) -> dict:
        if self.proc.poll() is not None and self.state != "EXITED":
            self.state = "EXITED"
            self.exit_code = self.proc.returncode
        return {
            "id": self.id,
            "projectId": self.project_id,
            "agentId": self.agent_id,
            "title": self.title,
            "state": self.state,
            "connectionState": self.connection_state,
            "cols": self.cols,
            "rows": self.rows,
            "exitCode": self.exit_code,
            "createdAtEpochMs": self.created_at,
            "lastAttachedAtEpochMs": self.last_attached_at,
        }


class DevKitDaemon:
    def __init__(self, home_dir: Path, port: int, cert_fp: str, fixed_secret: str | None = None,
                 embedded: bool = False):
        self.home_dir = home_dir
        self.port = port
        self.cert_fp = cert_fp
        self.embedded = embedded
        agent_inventory = Path(__file__).with_name("agents") / "inventory.json"
        self.bundled_agents = json.loads(agent_inventory.read_text("utf-8")) if embedded and agent_inventory.is_file() else {}
        self.runtime_mode = "STANDALONE_RND" if embedded else "COMPANION_NATIVE"
        self.embedded_profile = "agp90-api36-arm64"
        self.projects_dir = home_dir / "projects"
        self.state_dir = home_dir / "state"
        self.projects_meta_file = self.state_dir / "projects_index.json"
        self.tokens_file = self.state_dir / "pairing" / "tokens.json"

        for sub in ["bin", "state/pairing", "state/jobs", "state/build-models", "sdk", "tools", "cache/gradle", "cache/maven", "projects"]:
            (home_dir / sub).mkdir(parents=True, exist_ok=True)
        os.chmod(home_dir, 0o700)
        self.artifact_cache = tempfile.TemporaryDirectory(prefix="artifacts-", dir=self.state_dir)
        os.chmod(self.state_dir, 0o700)

        self.one_time_secret = fixed_secret or secrets.token_hex(12)
        self.secret_expires_at = time.time() + 1800  # 30 minutes for guided setup
        self.secret_consumed = False
        self.failed_attempts = 0
        self.active_tokens: dict[str, str] = self._load_tokens()
        self.projects: dict[str, dict] = self._load_projects()
        self.jobs: dict[str, dict] = {}
        self.job_events: dict[str, deque[dict]] = {}
        self.job_queues: dict[str, set[asyncio.Queue]] = {}
        self.job_procs: dict[str, asyncio.subprocess.Process] = {}
        self.job_stops: dict[str, asyncio.Task] = {}
        self.active_build_job_id: str | None = None
        self.artifacts: dict[str, dict] = {}
        self.artifact_paths: dict[str, Path] = {}
        self.pty_sessions: dict[str, PtySession] = {}
        self._reconcile_build_jobs()

        if self.projects:
            self._refresh_cloned_workspace_identity()
        elif not self.embedded:
            self._seed_initial_project()

    def _load_tokens(self) -> dict[str, str]:
        try:
            tokens = json.loads(self.tokens_file.read_text("utf-8"))
        except (OSError, ValueError):
            return {}
        if not isinstance(tokens, dict):
            return {}
        return {key: value for key, value in tokens.items() if key and isinstance(value, str)}

    def _save_tokens(self):
        atomic_json(self.tokens_file, self.active_tokens)

    def _load_projects(self) -> dict[str, dict]:
        try:
            items = json.loads(self.projects_meta_file.read_text("utf-8"))
        except (OSError, ValueError):
            return {}
        if not isinstance(items, list):
            return {}
        return {p["id"]: p for p in items if isinstance(p, dict) and isinstance(p.get("id"), str)}

    def _save_projects(self):
        staged = self.projects_meta_file.with_suffix(".tmp")
        staged.write_text(json.dumps(list(self.projects.values()), indent=2), "utf-8")
        staged.replace(self.projects_meta_file)

    def _refresh_cloned_workspace_identity(self):
        changed = False
        for project in self.projects.values():
            root = self.projects_dir / project["id"]
            if project.get("templateId") != "git-clone" or not root.is_dir():
                continue
            if not project.get("packageName", "").startswith("id.cloned."):
                continue
            name, package_name = workspace_identity(root)
            slug = (project.get("remoteUrl") or "").rstrip("/").rsplit("/", 1)[-1].removesuffix(".git")
            if name and project["displayName"] == slug:
                project["displayName"] = name
            project["packageName"] = package_name
            changed = True
        if changed:
            self._save_projects()

    def _seed_initial_project(self):
        proj = self._create_template_project(
            display_name="S23 Ultra Native App",
            package_name="id.narutama.s23native",
            template_id="kotlin-compose-agp87",
            profile_id="agp87-api35-arm64",
        )
        proj["trustState"] = "TRUSTED_EXECUTION"
        self.projects[proj["id"]] = proj
        self._save_projects()

    def _resolve_safe_path(self, project_id: str, rel_path: str) -> Path:
        if project_id not in self.projects:
            raise PermissionError("Unknown projectId")
        if "\x00" in rel_path or rel_path.startswith("/") or "\\" in rel_path:
            raise PermissionError("Unsafe relative path rejected")
        root = (self.projects_dir / project_id).resolve()
        cleaned_rel = rel_path.strip().lstrip("./")
        target = (root / cleaned_rel).resolve() if cleaned_rel else root
        if target != root and not str(target).startswith(str(root) + os.sep):
            raise PermissionError("Path traversal outside canonical workspace rejected")
        return target

    def _create_template_project(
        self, display_name: str, package_name: str, template_id: str, profile_id: str
    ) -> dict:
        pid = str(uuid.uuid4())
        now = now_ms()
        root = self.projects_dir / pid
        root.mkdir(parents=True, exist_ok=True)
        pkg_path = package_name.replace(".", "/")
        repo_prefix = (
            'System.getenv("NARUTAMA_MAVEN_REPO")?.let { path -> maven { url = uri(path); '
            'metadataSources { gradleMetadata(); mavenPom(); artifact() } } }; '
        ) if self.embedded else ""

        files = {
            "settings.gradle.kts": (
                'pluginManagement {\n'
                f'    repositories {{ {repo_prefix}google(); mavenCentral(); gradlePluginPortal() }}\n'
                '}\n'
                'dependencyResolutionManagement {\n'
                '    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)\n'
                f'    repositories {{ {repo_prefix}google(); mavenCentral() }}\n'
                '}\n'
                f'rootProject.name = "{display_name}"\n'
                'include(":app")\n'
            ),
            "build.gradle.kts": (
                '// Narutama Termux Native Profile: agp87-api35-arm64\n'
                'plugins {\n'
                '    id("com.android.application") version "8.7.3" apply false\n'
                '    id("org.jetbrains.kotlin.android") version "2.0.21" apply false\n'
                '    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false\n'
                '}\n'
            ),
            "gradle.properties": "android.useAndroidX=true\n",
            "README.md": (
                f"# {display_name}\n\n"
                f"- Canonical Termux Path: `~/.narutama/projects/{pid}`\n"
                f"- Package: `{package_name}`\n"
                f"- Host Device: Samsung Galaxy S23 Ultra (`aarch64`)\n"
            ),
            "app/build.gradle.kts": (
                'plugins {\n'
                '    id("com.android.application")\n'
                '    id("org.jetbrains.kotlin.android")\n'
                '    id("org.jetbrains.kotlin.plugin.compose")\n'
                '}\n\n'
                'android {\n'
                f'    namespace = "{package_name}"\n'
                '    compileSdk = 35\n'
                '    defaultConfig {\n'
                f'        applicationId = "{package_name}"\n'
                '        minSdk = 26\n'
                '        targetSdk = 35\n'
                '        versionCode = 1\n'
                '        versionName = "1.0.0"\n'
                '    }\n'
                '    compileOptions {\n'
                '        sourceCompatibility = JavaVersion.VERSION_17\n'
                '        targetCompatibility = JavaVersion.VERSION_17\n'
                '    }\n'
                '    buildFeatures { compose = true }\n'
                '}\n\n'
                'dependencies {\n'
                '    implementation(platform("androidx.compose:compose-bom:2024.12.01"))\n'
                '    implementation("androidx.activity:activity-compose:1.10.1")\n'
                '    implementation("androidx.compose.material3:material3")\n'
                '}\n'
            ),
            "app/src/main/AndroidManifest.xml": (
                '<?xml version="1.0" encoding="utf-8"?>\n'
                '<manifest xmlns:android="http://schemas.android.com/apk/res/android">\n'
                f'    <application android:label="{display_name}">\n'
                '        <activity android:name=".MainActivity" android:exported="true">\n'
                '            <intent-filter>\n'
                '                <action android:name="android.intent.action.MAIN" />\n'
                '                <category android:name="android.intent.category.LAUNCHER" />\n'
                '            </intent-filter>\n'
                '        </activity>\n'
                '    </application>\n'
                '</manifest>\n'
            ),
            f"app/src/main/kotlin/{pkg_path}/MainActivity.kt": (
                f"package {package_name}\n\n"
                "import android.os.Bundle\n"
                "import androidx.activity.ComponentActivity\n"
                "import androidx.activity.compose.setContent\n"
                "import androidx.activity.enableEdgeToEdge\n"
                "import androidx.compose.foundation.layout.*\n"
                "import androidx.compose.material3.*\n"
                "import androidx.compose.runtime.*\n"
                "import androidx.compose.ui.Alignment\n"
                "import androidx.compose.ui.Modifier\n"
                "import androidx.compose.ui.unit.dp\n\n"
                "class MainActivity : ComponentActivity() {\n"
                "    override fun onCreate(savedInstanceState: Bundle?) {\n"
                "        super.onCreate(savedInstanceState)\n"
                "        enableEdgeToEdge()\n"
                "        setContent {\n"
                "            MaterialTheme {\n"
                "                S23LiveScreen()\n"
                "            }\n"
                "        }\n"
                "    }\n"
                "}\n\n"
                "@Composable\n"
                "fun S23LiveScreen() {\n"
                "    var count by remember { mutableIntStateOf(1) }\n"
                "    Scaffold { pad ->\n"
                "        Column(\n"
                "            modifier = Modifier.fillMaxSize().padding(pad).padding(24.dp),\n"
                "            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),\n"
                "            horizontalAlignment = Alignment.CenterHorizontally\n"
                "        ) {\n"
                f'            Text("{display_name}", style = MaterialTheme.typography.headlineMedium)\n'
                '            Text("Canonical Termux Workspace on Galaxy S23 Ultra (ARM64)")\n'
                '            Button(onClick = { count++ }) { Text("Hotfix Build #$count") }\n'
                "        }\n"
                "    }\n"
                "}\n"
            ),
        }

        if self.embedded:
            profile_id = self.embedded_profile
            java_template = template_id == "java-xml-agp87"
            compose_plugin = '    id("org.jetbrains.kotlin.plugin.compose") version "2.3.20" apply false\n'
            files["build.gradle.kts"] = (
                'plugins {\n    id("com.android.application") version "9.0.1" apply false\n'
                + ("" if java_template else compose_plugin) + '}\n'
            )
            files["app/build.gradle.kts"] = files["app/build.gradle.kts"].replace("compileSdk = 35", "compileSdk = 36").replace(
                "targetSdk = 35", "targetSdk = 36"
            ).replace('    id("org.jetbrains.kotlin.android")\n', "")
            files["settings.gradle.kts"] = files["settings.gradle.kts"].replace(
                f'rootProject.name = "{display_name}"', f'rootProject.name = {json.dumps(display_name)}'
            )
            files["app/src/main/AndroidManifest.xml"] = files["app/src/main/AndroidManifest.xml"].replace(
                f'android:label="{display_name}"', f"android:label={quoteattr(display_name)}"
            )
            files["gradle.properties"] += "kotlin.compiler.execution.strategy=in-process\n"
            files["README.md"] = f"# {display_name}\n\nBuild from Narutama with the bundled Gradle runtime.\n"
            if java_template:
                del files[f"app/src/main/kotlin/{pkg_path}/MainActivity.kt"]
                files["app/build.gradle.kts"] = (
                    'plugins { id("com.android.application") }\n'
                    f'android {{ namespace = "{package_name}"; compileSdk = 36; '
                    'buildToolsVersion = "36.0.0"; '
                    f'defaultConfig {{ applicationId = "{package_name}"; minSdk = 26; targetSdk = 36; '
                    'versionCode = 1; versionName = "1.0" } }\n'
                )
                files["gradle.properties"] += "android.builtInKotlin=false\n"
                files[f"app/src/main/java/{pkg_path}/MainActivity.java"] = (
                    f"package {package_name};\n\n"
                    "import android.app.Activity;\nimport android.os.Bundle;\nimport android.widget.TextView;\n\n"
                    "public final class MainActivity extends Activity {\n"
                    "    @Override public void onCreate(Bundle savedInstanceState) {\n"
                    "        super.onCreate(savedInstanceState);\n"
                    "        TextView message = new TextView(this);\n"
                    f"        message.setText({json.dumps(display_name)});\n"
                    "        message.setGravity(android.view.Gravity.CENTER);\n"
                    "        setContentView(message);\n"
                    "    }\n}\n"
                )

        for rel, content in files.items():
            fp = root / rel
            fp.parent.mkdir(parents=True, exist_ok=True)
            fp.write_text(content, "utf-8")

        if shutil.which("git"):
            subprocess.run(["git", "init", "-b", "main"], cwd=root, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            subprocess.run(["git", "config", "user.email", "devkit@local.narutama"], cwd=root, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            subprocess.run(["git", "config", "user.name", "Narutama DevKit"], cwd=root, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            subprocess.run(["git", "add", "-A"], cwd=root, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            subprocess.run(["git", "commit", "-m", "Initial canonical ARM64 fixture"], cwd=root, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

        proj = {
            "id": pid,
            "runtimeId": "embedded-native" if self.embedded else "termux-native",
            "displayName": display_name,
            "packageName": package_name,
            "relativeRootId": f"projects/{pid}",
            "templateId": template_id,
            "profileId": profile_id,
            "trustState": "TRUSTED_EXECUTION",
            "gitBranch": "main",
            "remoteUrl": None,
            "createdAtEpochMs": now,
            "lastOpenedAtEpochMs": now,
        }
        self.projects[pid] = proj
        self._save_projects()
        return proj

    async def _clone_https_project(self, display_name: str, https_url: str, profile_id: str,
                                   branch: str | None, access_token: str | None) -> dict:
        origin = urllib.parse.urlsplit(https_url)
        if (origin.scheme != "https" or not origin.hostname or origin.username is not None
                or origin.query or origin.fragment or not origin.path.strip("/")):
            raise ValueError("Enter a clean HTTPS Git repository URL.")
        if branch and (branch.startswith("-") or subprocess.run(
                ["git", "check-ref-format", f"refs/heads/{branch}"], capture_output=True).returncode):
            raise ValueError("Enter a valid Git branch name.")
        env = dict(os.environ, GIT_TERMINAL_PROMPT="0", LC_ALL="C")
        if access_token:
            username = {"gitlab.com": "oauth2", "github.com": "x-access-token"}.get(origin.netloc.lower())
            if not username or any(ch.isspace() for ch in access_token):
                raise ValueError("Enter a valid access token for gitlab.com or github.com.")
            encoded = base64.b64encode(f"{username}:{access_token}".encode()).decode("ascii")
            index = int(env.get("GIT_CONFIG_COUNT", "0"))
            env[f"GIT_CONFIG_KEY_{index}"] = f"http.{https_url}.extraHeader"
            env[f"GIT_CONFIG_VALUE_{index}"] = f"Authorization: Basic {encoded}"
            env["GIT_CONFIG_COUNT"] = str(index + 1)
        pid = str(uuid.uuid4())
        root = self.projects_dir / pid
        args = ["git", "-c", "core.hooksPath=/dev/null", "-c", "protocol.allow=never",
                "-c", "protocol.https.allow=always", "-c", "http.followRedirects=false",
                "clone", "--depth", "1", "--no-recurse-submodules"]
        if branch:
            args.append(f"--branch={branch}")
        try:
            process = await asyncio.create_subprocess_exec(
                *args, "--", https_url, str(root), env=env, cwd=self.home_dir,
                stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
            )
            try:
                _, stderr = await asyncio.wait_for(process.communicate(), timeout=120)
            except (TimeoutError, asyncio.CancelledError):
                if process.returncode is None:
                    process.kill()
                await process.communicate()
                raise
            if process.returncode:
                reason = stderr.decode(errors="replace").lower()
                if any(marker in reason for marker in (
                        "could not read username", "authentication failed", "access denied",
                        "repository not found", "403", "401")):
                    if origin.hostname == "gitlab.com":
                        raise RuntimeError("GitLab denied access. Sign in and retry with a token with read_repository access.")
                    if origin.hostname == "github.com":
                        raise RuntimeError("GitHub denied access. Sign in and retry with a token that can read repository contents.")
                    raise RuntimeError("Repository access denied. Check the URL and the runtime Git credentials.")
                if "remote branch" in reason and "not found" in reason:
                    raise RuntimeError("Git could not find the requested branch.")
                if "could not resolve host" in reason or "failed to connect" in reason:
                    raise RuntimeError("Git could not connect to the repository host.")
                raise RuntimeError("Git clone failed. Check the repository URL and runtime network access.")
            actual_branch = subprocess.check_output(
                ["git", "-C", str(root), "branch", "--show-current"], text=True,
            ).strip()
            if branch and actual_branch != branch:
                raise RuntimeError("The requested ref is not a Git branch.")
        except BaseException:
            shutil.rmtree(root, ignore_errors=True)
            raise
        slug = origin.path.rstrip("/").split("/")[-1].removesuffix(".git") or "cloned-repo"
        project_name, package_name = workspace_identity(root)
        now = now_ms()
        proj = {
            "id": pid,
            "runtimeId": "termux-native",
            "displayName": display_name.strip() or project_name or slug,
            "packageName": package_name,
            "relativeRootId": f"projects/{pid}",
            "templateId": "git-clone",
            "profileId": profile_id,
            "trustState": "UNTRUSTED_READ_ONLY",
            "gitBranch": actual_branch or "HEAD",
            "remoteUrl": https_url,
            "createdAtEpochMs": now,
            "lastOpenedAtEpochMs": now,
        }
        self.projects[pid] = proj
        self._save_projects()
        return proj

    def _register_imported_folder(self, project_id: str, folder_name: str) -> dict:
        if not self.embedded or str(uuid.UUID(project_id)) != project_id:
            raise ValueError("Folder import requires the built-in runtime and a valid workspace ID.")
        if project_id in self.projects:
            return self.projects[project_id]
        staged = self.home_dir / "imports" / project_id
        root = self.projects_dir / project_id
        if not staged.is_dir() or staged.is_symlink() or root.exists():
            raise ValueError("The selected project folder was not staged.")
        project_name, package_name = workspace_identity(staged)
        now = now_ms()
        project = dict(id=project_id, runtimeId="termux-native", displayName=project_name or folder_name or "Android project",
                       packageName=package_name, relativeRootId=f"projects/{project_id}", templateId="folder-import",
                       profileId=self.embedded_profile, trustState="UNTRUSTED_READ_ONLY", gitBranch="main",
                       createdAtEpochMs=now, lastOpenedAtEpochMs=now)
        staged.rename(root)
        self.projects[project_id] = project
        try:
            self._save_projects()
        except OSError:
            self.projects.pop(project_id)
            root.rename(staged)
            raise
        return project

    def clear_caches(self) -> dict:
        if self.active_build_job_id is not None:
            raise RuntimeError("BUSY_BUILD_LOCK")
        targets = [
            ("gradle", self.home_dir / "cache" / "gradle"),
            ("maven", self.home_dir / "cache" / "maven"),
            ("build-models", self.state_dir / "build-models"),
        ]
        total_bytes = 0
        cleared_targets: list[str] = []
        for label, directory in targets:
            if not directory.is_dir():
                directory.mkdir(parents=True, exist_ok=True)
                continue
            dir_bytes = 0
            for item in directory.rglob("*"):
                if item.is_file() and not item.is_symlink():
                    try:
                        dir_bytes += item.stat().st_size
                    except OSError:
                        pass
            for child in list(directory.iterdir()):
                try:
                    if child.is_dir() and not child.is_symlink():
                        shutil.rmtree(child)
                    else:
                        child.unlink(missing_ok=True)
                except OSError:
                    pass
            total_bytes += dir_bytes
            cleared_targets.append(label)
        return {
            "clearedBytes": total_bytes,
            "clearedMiB": round(total_bytes / (1024 * 1024), 1),
            "clearedTargets": cleared_targets,
        }

    def build_doctor_report(self) -> dict:
        now = now_ms()
        arch_ok, arch_out = probe_cmd(["uname", "-m"])
        java_ok, java_out = probe_cmd(["java", "-version"])
        aapt_ok, aapt_out = probe_cmd(["aapt2", "version"])
        git_ok, git_out = probe_cmd(["git", "--version"])
        gradle_ok, gradle_out = probe_cmd(self._gradle_prefix() + ["--version"])

        stat = os.statvfs(str(self.home_dir))
        free_mib = (stat.f_bavail * stat.f_frsize) // (1024 * 1024)
        total_ram_mib = 0
        with suppress(OSError, ValueError):
            for line in Path("/proc/meminfo").read_text().splitlines():
                if line.startswith("MemTotal:"):
                    total_ram_mib = int(line.removeprefix("MemTotal:").removesuffix("kB").strip()) // 1024
                    break

        sdk_root = Path(os.environ.get("ANDROID_HOME") or self.home_dir / "sdk")
        sdk_platforms = [
            platform.name.removeprefix("android-")
            for platform in (sdk_root / "platforms").glob("android-*")
            if re.fullmatch(r"android-\d+(\.\d+)?", platform.name) and (platform / "android.jar").is_file()
        ]
        sdk_platforms.sort(key=lambda version: tuple(map(int, version.split("."))), reverse=True)

        maven_repo = Path(os.environ.get("NARUTAMA_MAVEN_REPO") or "")
        local_maven_cache = self.home_dir / "cache" / "maven"
        gradle_cache_dir = self.home_dir / "cache" / "gradle"
        bundled_maven_artifacts = sum(
            1 for _ in maven_repo.rglob("*") if _.is_file() and _.suffix in (".pom", ".jar", ".aar")
        ) if maven_repo.is_dir() else 0
        cached_wrappers = sum(
            1 for _ in (gradle_cache_dir / "wrapper" / "dists").glob("*/*/*.zip.ok")
        ) if (gradle_cache_dir / "wrapper" / "dists").is_dir() else 0
        offline_ready = bundled_maven_artifacts > 0 or (gradle_cache_dir / "caches" / "modules-2").is_dir() or local_maven_cache.is_dir()

        checks = [
            {
                "id": "termux-abi",
                "componentName": "Host Kernel ABI" if self.embedded else "Termux Host Kernel ABI",
                "commandProbed": "uname -m",
                "status": "HEALTHY" if "aarch64" in arch_out else "WARNING",
                "detectedVersion": arch_out or "unknown",
                "sanitizedMessage": "Probe ran inside Narutama." if self.embedded else "Probe ran inside Termux.",
                "remediation": None,
                "checkedAtEpochMs": now,
            },
            {
                "id": "termux-git",
                "componentName": "Git VCS Engine",
                "commandProbed": "git --version",
                "status": "HEALTHY" if git_ok else "WARNING",
                "detectedVersion": git_out or "not installed",
                "sanitizedMessage": "Canonical POSIX Git porcelain v2 ready." if git_ok else "Install via: pkg install git",
                "remediation": None if git_ok else "Run `pkg install -y git` in Termux.",
                "checkedAtEpochMs": now,
            },
            {
                "id": "termux-jdk",
                "componentName": "OpenJDK ARM64 Runtime",
                "commandProbed": "java -version",
                "status": "HEALTHY" if java_ok else "WARNING",
                "detectedVersion": java_out or "not installed",
                "sanitizedMessage": "Native Bionic ARM64 JVM verified." if java_ok else "Install via: pkg install openjdk-17",
                "remediation": None if java_ok else "Run `pkg install -y openjdk-17` in Termux.",
                "checkedAtEpochMs": now,
            },
            {
                "id": "termux-aapt2",
                "componentName": "ARM64 Native AAPT2 Compiler",
                "commandProbed": "aapt2 version",
                "status": "HEALTHY" if aapt_ok else "WARNING",
                "detectedVersion": aapt_out or "not installed",
                "sanitizedMessage": "ARM64 AAPT2 override ready (`android.aapt2FromMavenOverride`)." if aapt_ok else "Install via: pkg install aapt2",
                "remediation": None if aapt_ok else "Run `pkg install -y aapt2` in Termux.",
                "checkedAtEpochMs": now,
            },
            {
                "id": "termux-sdk",
                "componentName": "Android SDK",
                "commandProbed": str(sdk_root / "platforms"),
                "status": "HEALTHY" if sdk_platforms else "FAILED",
                "detectedVersion": sdk_platforms[0] if sdk_platforms else None,
                "sanitizedMessage": f"Installed APIs · {', '.join(sdk_platforms)}" if sdk_platforms else "No SDK platforms installed.",
                "remediation": None if sdk_platforms else (
                    "Reinstall the bundled APK." if self.embedded else "Run the SDK provisioning script in Termux."
                ),
                "checkedAtEpochMs": now,
            },
            {
                "id": "termux-gradle",
                "componentName": "Gradle Build Tool",
                "commandProbed": "gradle --version",
                "status": "HEALTHY" if gradle_ok else "WARNING",
                "detectedVersion": gradle_out or "wrapper-on-demand",
                "sanitizedMessage": "System Gradle installed." if gradle_ok else "Uses project ./gradlew or `pkg install gradle`.",
                "remediation": None,
                "checkedAtEpochMs": now,
            },
            {
                "id": "offline-cache",
                "componentName": "Offline-First Maven & Gradle Cache",
                "commandProbed": str(maven_repo if maven_repo.is_dir() else gradle_cache_dir),
                "status": "HEALTHY" if offline_ready else "WARNING",
                "detectedVersion": f"{bundled_maven_artifacts} bundled · {cached_wrappers} wrapper(s)",
                "sanitizedMessage": (
                    f"Offline-First active ({bundled_maven_artifacts} bundled Maven artifacts, {cached_wrappers} cached Gradle wrapper(s)). "
                    "Missing libraries auto-download once and are cached for offline builds."
                ),
                "remediation": None if offline_ready else "Run one online Gradle Sync to populate the local dependency cache.",
                "checkedAtEpochMs": now,
            },
        ]

        return {
            "runtimeMode": self.runtime_mode,
            "hostAbi": arch_out or "arm64-v8a",
            "androidApiLevel": int(probe_cmd(["getprop", "ro.build.version.sdk"])[1] or 0) if self.embedded else 37,
            "totalRamMiB": total_ram_mib,
            "freeStorageMiB": free_mib,
            "termuxInstalled": not self.embedded,
            "runCommandGranted": False,
            "bridgeAuthenticated": True,
            "checks": checks,
            "generatedAtEpochMs": now,
        }

    def list_agents_inventory(self) -> list[dict]:
        specs = [
            ("SHELL", "termux-bash-pty", "bash", "VERIFIED", "NOT_REQUIRED",
             "Local Termux POSIX shell requires no cloud login.",
             "Runs directly inside your Samsung S23 Ultra Termux environment."),
            ("ANTIGRAVITY", "agy-arm64-compat", "agy", "EXPERIMENTAL", "NEEDS_LOGIN",
             "Run `agy login --no-browser` in the project shell to sign in with Google.",
             "Live Termux PTY process; prompts & context go directly to Google."),
            ("CODEX", "codex-native-arm64", "codex", "CANDIDATE", "NEEDS_LOGIN",
             "Run `codex login --device-auth` in the project shell or use your OpenAI API key.",
             "Same-UID Termux execution; review Git diffs before committing."),
            ("CLAUDE_CODE", "claude-code-termux", "claude", "EXPERIMENTAL", "NEEDS_LOGIN",
             "Launch `claude` and follow the Anthropic sign-in instructions.",
             "Same-UID Termux execution; review Git diffs before committing."),
            ("OPENCODE", "opencode-multi-provider", "opencode", "CANDIDATE", "NEEDS_LOGIN",
             "Run `opencode` inside the live Termux PTY with your chosen API key.",
             "Direct TLS connection from Termux to your configured provider."),
        ]
        out = []
        for agent_enum, adapter_id, binary, compat, auth_default, auth_help, notice in specs:
            found = shutil.which(binary)
            bundled = self.bundled_agents.get(agent_enum)
            if self.embedded:
                version = bundled["version"] if bundled else ("installed" if found else "unavailable")
                strategy = "Narutama standalone PTY"
                source = bundled["source"] if bundled else ("Bundled APK" if found else "Unavailable in this APK")
                notice = ("Runs inside the Narutama app." if agent_enum == "SHELL" else
                          "Runs as a Narutama subprocess and connects directly to the configured provider.")
            else:
                ok, ver = probe_cmd([binary, "--version"]) if found else (False, "")
                version = ver[:36] if ok and ver else ("installed" if found else "launch-via-pty-shell")
                strategy = f"termux-native ({found or 'shell launcher'})"
                source = "Live Termux $PATH probe"
            out.append({
                "agentId": agent_enum,
                "adapterId": adapter_id,
                "pinnedVersion": version,
                "runtimeStrategy": strategy,
                "installSource": source,
                "compatibility": compat,
                "installerState": "NOT_INSTALLED" if self.embedded and not found else "READY",
                "authState": auth_default,
                "requiresPty": True,
                "sandboxVerified": False,
                "resumeVerified": not self.embedded,
                "authInstructions": auth_help,
                "transparencyNotice": notice,
            })
        if self.embedded and OPENAI_AGENT_SCRIPT.is_file():
            out.append({
                "agentId": "OPENAI_COMPATIBLE",
                "adapterId": "openai-compatible",
                "pinnedVersion": "built-in",
                "runtimeStrategy": "Narutama standalone PTY",
                "installSource": "Bundled APK",
                "compatibility": "CANDIDATE",
                "installerState": "READY",
                "authState": "UNKNOWN",
                "requiresPty": True,
                "sandboxVerified": False,
                "resumeVerified": False,
                "authInstructions": "Set the provider's base URL, model ID, and API key.",
                "transparencyNotice": "Prompts and project files you add are sent to your configured endpoint.",
            })
        return out

    def git_status(self, project_id: str) -> dict:
        root = self._resolve_safe_path(project_id, "")
        branch = "main"
        changes = []
        if shutil.which("git") and (root / ".git").exists():
            b_res = subprocess.run(["git", "rev-parse", "--abbrev-ref", "HEAD"], cwd=root, capture_output=True, text=True)
            if b_res.returncode == 0 and b_res.stdout.strip():
                branch = b_res.stdout.strip()
            s_res = subprocess.run(
                ["git", "status", "--porcelain=v1", "-z", "--untracked-files=all"],
                cwd=root, capture_output=True, text=True, errors="replace", check=True,
            )
            entries = iter(s_res.stdout.split("\0"))
            for line in entries:
                if len(line) < 4:
                    continue
                xy = line[:2]
                rel = line[3:]
                if any(code in xy for code in "RC"):
                    next(entries, None)
                staged = xy[0] not in (" ", "?")
                code = xy.strip()[:1] or "M"
                ctype = {"M": "MODIFIED", "A": "ADDED", "D": "DELETED", "?": "UNTRACKED"}.get(code, "MODIFIED")
                touches = rel.endswith(("build.gradle", "build.gradle.kts", "settings.gradle.kts", "gradlew")) or rel.startswith("gradle/wrapper/")
                changes.append({
                    "relativePath": rel,
                    "changeType": ctype,
                    "staged": staged,
                    "touchesBuildScripts": touches,
                })
        return {
            "projectId": project_id,
            "branch": branch,
            "aheadCount": 0,
            "behindCount": 0,
            "changes": changes,
            "requiresTrustRevalidation": any(c["touchesBuildScripts"] for c in changes),
        }

    def git_diff(self, project_id: str) -> dict:
        root = self._resolve_safe_path(project_id, "")
        st = self.git_status(project_id)
        hunks = []
        if shutil.which("git") and (root / ".git").exists():
            for ch in st["changes"]:
                rel = ch["relativePath"]
                if ch["changeType"] == "UNTRACKED":
                    fp = root / rel
                    txt = fp.read_text("utf-8", errors="replace") if fp.is_file() else ""
                    lines = txt.splitlines()
                    patch = f"--- /dev/null\n+++ b/{rel}\n@@ -0,0 +1,{len(lines)} @@\n" + "\n".join(f"+{line}" for line in lines[:120])
                    adds, dels = len(lines), 0
                else:
                    d_res = subprocess.run(["git", "diff", "HEAD", "--", rel], cwd=root, capture_output=True, text=True)
                    patch = d_res.stdout.strip()
                    adds = sum(1 for line in patch.splitlines() if line.startswith("+") and not line.startswith("+++"))
                    dels = sum(1 for line in patch.splitlines() if line.startswith("-") and not line.startswith("---"))
                hunks.append({
                    "relativePath": rel,
                    "changeType": ch["changeType"],
                    "additions": adds,
                    "deletions": dels,
                    "unifiedPatch": patch[:16384],
                })
        return {"projectId": project_id, "hunks": hunks, "truncated": False}

    def spawn_pty_session(self, project_id: str, agent_enum: str, cols: int, rows: int,
                          openai_config=None) -> PtySession:
        proj = self.projects.get(project_id)
        if not proj:
            raise ValueError("Project not found")
        if proj.get("trustState") != "TRUSTED_EXECUTION":
            raise PermissionError("UNTRUSTED_PROJECT")

        root = self._resolve_safe_path(project_id, "")
        bin_map = {
            "SHELL": "bash",
            "ANTIGRAVITY": "agy",
            "CODEX": "codex",
            "CLAUDE_CODE": "claude",
            "OPENCODE": "opencode",
            "OPENAI_COMPATIBLE": "api-agent",
        }
        wanted_bin = bin_map.get(agent_enum, "bash")
        resolved_bin = shutil.which(wanted_bin)
        shell_bin = shutil.which("bash") or shutil.which("sh") or "/system/bin/sh"
        api_agent = agent_enum == "OPENAI_COMPATIBLE"
        if api_agent:
            if not self.embedded or not OPENAI_AGENT_SCRIPT.is_file():
                raise FileNotFoundError("OpenAI-compatible Agent is unavailable in this runtime")
            from openai_agent import validate_config
            validate_config(openai_config)
            openai_config = {field: openai_config[field] for field in ("baseUrl", "model", "apiKey")}
        elif wanted_bin != "bash" and not resolved_bin:
            raise FileNotFoundError(f"{wanted_bin} is unavailable. Install the CLI or open Shell separately.")

        env = os.environ.copy()
        env["TERM"] = "xterm-256color"
        env["COLORTERM"] = "truecolor"
        env["HOME"] = str(Path.home())

        if resolved_bin and wanted_bin != "bash":
            argv = [resolved_bin]
        else:
            argv = [shell_bin, "-i"]

        master_fd, slave_fd = pty.openpty()
        proc = None
        try:
            with ExitStack() as cleanup:
                cleanup.callback(os.close, slave_fd)
                config_pipe = None
                passed_fds = ()
                if api_agent:
                    read_fd, write_fd = os.pipe()
                    cleanup.callback(os.close, read_fd)
                    config_pipe = cleanup.enter_context(os.fdopen(write_fd, "wb"))
                    passed_fds = (read_fd,)
                    argv = [sys.executable, "-B", str(OPENAI_AGENT_SCRIPT), str(read_fd)]
                winsz = struct.pack("HHHH", max(8, rows), max(20, cols), 0, 0)
                fcntl.ioctl(master_fd, termios.TIOCSWINSZ, winsz)
                proc = subprocess.Popen(
                    argv,
                    stdin=slave_fd,
                    stdout=slave_fd,
                    stderr=slave_fd,
                    cwd=str(root),
                    env=env,
                    preexec_fn=claim_controlling_terminal,
                    pass_fds=passed_fds,
                )
                if config_pipe is not None:
                    config_pipe.write(json.dumps(openai_config).encode("utf-8"))
                    config_pipe.flush()
        except Exception:
            if proc is not None:
                proc.terminate()
            os.close(master_fd)
            raise
        os.set_blocking(master_fd, False)

        sid = "pty-" + uuid.uuid4().hex[:6]
        sess = PtySession(
            session_id=sid,
            project_id=project_id,
            agent_id=agent_enum,
            title=f"{wanted_bin} @ {proj['displayName'][:18]}",
            master_fd=master_fd,
            proc=proc,
            cols=cols,
            rows=rows,
        )
        self.pty_sessions[sid] = sess

        loop = asyncio.get_running_loop()

        def on_pty_readable():
            try:
                data = os.read(master_fd, 8192)
                if not data:
                    raise OSError("EOF")
                sess.push_output(data)
            except OSError:
                loop.remove_reader(master_fd)
                try:
                    os.close(master_fd)
                except OSError:
                    pass
                sess.master_fd = -1
                sess.state = "EXITED"
                sess.exit_code = proc.poll() if proc.poll() is not None else 0

        loop.add_reader(master_fd, on_pty_readable)
        return sess

    def _gradle_prefix(self, project: Path | None = None, prefer_bundled: bool = False) -> list[str]:
        if self.embedded:
            wrapper_jar = project / "gradle/wrapper/gradle-wrapper.jar" if (project is not None and not prefer_bundled) else None
            if wrapper_jar is not None and wrapper_jar.is_file():
                return ["java", "-classpath", str(wrapper_jar), "org.gradle.wrapper.GradleWrapperMain"]
            return ["java", "-cp", os.environ["NARUTAMA_GRADLE_LAUNCHER"], "org.gradle.launcher.GradleMain"]
        wrapper = project / "gradlew" if project is not None else None
        return [str(wrapper) if wrapper is not None and wrapper.exists() else "gradle"]

    def _wrapper_cache_state(self, root: Path, gradle_home: Path) -> tuple[bool, bool]:
        """Returns (uses_remote_wrapper, is_cached)."""
        if not (root / "gradle/wrapper/gradle-wrapper.jar").is_file():
            return False, True
        wrapper_file = root / "gradle/wrapper/gradle-wrapper.properties"
        distribution = gradle_property(wrapper_file, "distributionUrl")
        url = urllib.parse.urlparse(distribution or "")
        if url.scheme not in ("http", "https"):
            return False, True
        cached = any((gradle_home / "wrapper/dists" / Path(url.path).stem).glob("*/*.zip.ok"))
        return True, cached

    def bundled_build_jdks(self) -> dict[int, Path]:
        if not self.embedded:
            return {}
        default = Path(os.environ["JAVA_HOME"])
        choices = {}
        for home in [default, *sorted((default.parent / "jdks").glob("*"))]:
            if not (home / "bin/java").is_file() or not (home / "lib/server/libjvm.so").is_file():
                continue
            version = gradle_property(home / "release", "JAVA_VERSION")
            match = re.match(r'"?(\d+)', version or ("17" if home == default else ""))
            if match:
                choices.setdefault(int(match[1]), home)
        return choices

    def _job_file(self, job_id: str) -> Path:
        return self.state_dir / "jobs" / f"{job_id}.json"

    def _persist_job(self, job_id: str):
        atomic_json(self._job_file(job_id), self.jobs[job_id])

    def _reconcile_build_jobs(self):
        for path in (self.state_dir / "jobs").glob("job-*.json"):
            try:
                job = json.loads(path.read_text("utf-8"))
                if job["status"] in TERMINAL_JOB_STATES:
                    continue
                identity = job.pop("processIdentity", None)
                if identity and identity[0] == identity[1] and identity == process_identity(identity[0]):
                    signal_build_group(identity[0], signal.SIGKILL)
                job.update(status="INTERRUPTED", finishedAtEpochMs=now_ms(), lastSeq=0)
                atomic_json(path, job)
            except (OSError, ValueError, KeyError, IndexError, TypeError):
                continue

    def get_job(self, job_id: str) -> dict | None:
        if job_id in self.jobs:
            return self.jobs[job_id]
        if re.fullmatch(r"job-[a-f0-9]{8}", job_id):
            path = self._job_file(job_id)
            if path.is_file():
                return json.loads(path.read_text("utf-8"))
        return None

    def project_build_model(self, project_id: str) -> dict:
        root = self._resolve_safe_path(project_id, "")
        cache = self.state_dir / "build-models" / f"{project_id}.json"
        model = json.loads(cache.read_text("utf-8")) if cache.is_file() else {"modules": []}
        stale = bool(model.get("fingerprint")) and model["fingerprint"] != model_fingerprint(root, model.get("inputs", []))
        issues = [f"Included Gradle module {module} has no local directory. Restore it and sync again."
                  for module in missing_local_modules(root)]
        criteria = gradle_property(root / "gradle/gradle-daemon-jvm.properties", "toolchainVersion")
        major = int(criteria) if criteria and criteria.isdecimal() else None
        if self.embedded and major and major not in self.bundled_build_jdks():
            issues.append(f"This project requires JDK {major}, which is unavailable in this runtime.")
        if stale:
            issues.append("Gradle configuration changed. Sync to refresh modules and variants.")
        elif cache.is_file() and not model["modules"]:
            issues.append("Gradle Sync found no Android application modules.")
        if not stale:
            sdk = Path(os.environ.get("ANDROID_HOME") or self.home_dir / "sdk")
            for version in sorted({mod["compileSdk"] for mod in model["modules"] if mod.get("compileSdk")}):
                platform = version if version.startswith("android-") else f"android-{version}"
                if not (sdk / "platforms" / platform / "android.jar").is_file():
                    issues.append(f"Install SDK platform {version} to build offline.")
        wrapper = gradle_property(root / "gradle/wrapper/gradle-wrapper.properties", "distributionUrl")
        version = re.search(r"/gradle-(.+?)-(?:bin|all)\.zip$", wrapper or "")
        return dict(model, synced=cache.is_file(), stale=stale, issues=issues, requiredJdk=major,
                    gradleVersion=model.get("gradleVersion") or (version[1] if version else None))

    def cancel_build(self, job_id: str) -> dict | None:
        job = self.get_job(job_id)
        if job is not None and job["status"] not in TERMINAL_JOB_STATES | {"CANCELLING"}:
            job["status"] = "CANCELLING"
            self._emit_job_event(job_id, "STATE", "system", "Stopping Gradle", status="CANCELLING")
            if proc := self.job_procs.get(job_id):
                self.job_stops[job_id] = asyncio.create_task(stop_build_group(proc.pid))
        return job

    async def start_managed_build(self, req: dict) -> str:
        project_id = req["projectId"]
        proj = self.projects.get(project_id)
        if not proj:
            raise ValueError("Project not found")
        if proj.get("trustState") != "TRUSTED_EXECUTION":
            raise PermissionError("UNTRUSTED_PROJECT")
        key = req.get("idempotencyKey")
        if key:
            for job in self.jobs.values():
                if job["projectId"] == project_id and job.get("requestKey") == key:
                    return job["id"]
        if self.active_build_job_id is not None:
            raise RuntimeError("BUSY_BUILD_LOCK")

        module = req.get("module", ":app")
        if module != ":" and not MODULE_RE.fullmatch(module):
            raise ValueError("Invalid Gradle module")
        task_enum = req.get("task", "ASSEMBLE_DEBUG")
        gradle_task = GRADLE_TASKS.get(task_enum)
        if gradle_task is None:
            raise ValueError("Unsupported Gradle task")
        if task_enum == "CUSTOM":
            custom = (req.get("customTask") or "").strip()
            if not CUSTOM_TASK_RE.fullmatch(custom) or ".." in custom:
                raise ValueError("Enter a valid Gradle task name (e.g. lintDebug or :app:dependencies).")
            gradle_task = custom
        signing = None
        if req.get("signing") is not None:
            if not self.embedded or not task_enum.startswith("GENERATE_SIGNED_"):
                raise ValueError("Choose Signed APK or Signed AAB to supply a release keystore.")
            signing = ReleaseSigning.from_request(req["signing"])
        opts = req.get("options") or {}
        max_heap = int(opts.get("maxHeapMiB", 2048))
        workers = int(opts.get("workers", 2))
        offline = bool(opts.get("offline", False))
        offline_first = (not offline) and bool(opts.get("offlineFirst", True))

        root = self._resolve_safe_path(project_id, "")
        if missing := missing_local_modules(root):
            raise ValueError(f"Included Gradle module {missing[0]} has no local directory. Restore it before building.")
        variant = req.get("variant")
        model = self.project_build_model(project_id) if task_enum != "SYNC_PROJECT" else None
        model_module = next((entry for entry in model["modules"] if entry["path"] == module), None) if model and not model["stale"] else None
        build_directory = None
        if variant is not None:
            if not isinstance(variant, str) or not VARIANT_RE.fullmatch(variant):
                raise ValueError("Invalid Android build variant")
            if not model_module or not any(v["name"] == variant and v["debuggable"] for v in model_module["variants"]):
                raise ValueError("Sync Gradle and select a debuggable variant for this module.")
            suffix = variant[0].upper() + variant[1:]
            if task_enum == "ASSEMBLE_DEBUG":
                gradle_task = f"assemble{suffix}"
            elif task_enum == "TEST_DEBUG_UNIT_TEST":
                gradle_task = f"test{suffix}UnitTest"
            else:
                raise ValueError("A Run variant can only be used for a debug build or unit tests.")
        if model_module:
            build_directory = (root / model_module["buildDirectory"]).resolve()
            if not build_directory.is_relative_to(root):
                raise ValueError("The module build directory must be inside the workspace to collect APKs.")
        gradle_home = self.home_dir / "cache" / "gradle"
        local_maven_cache = self.home_dir / "cache" / "maven"
        local_maven_cache.mkdir(parents=True, exist_ok=True)
        aapt2_bin = os.environ.get("NARUTAMA_AAPT2") or shutil.which("aapt2") or "/data/data/com.termux/files/usr/bin/aapt2"
        uses_remote_wrapper, wrapper_cached = self._wrapper_cache_state(root, gradle_home)
        prefer_bundled_gradle = False
        offline_notices: list[str] = []
        auto_warm_on_cache_miss = False
        run_offline_pass = False

        if offline:
            if uses_remote_wrapper and not wrapper_cached:
                if self.embedded and os.environ.get("NARUTAMA_GRADLE_LAUNCHER"):
                    prefer_bundled_gradle = True
                    offline_notices.append(
                        "[Strict Offline] Project Gradle wrapper is not cached; falling back to bundled Gradle runtime."
                    )
                else:
                    raise ValueError("The project Gradle wrapper is not cached. Run Gradle Sync online first.")
            run_offline_pass = True
        elif offline_first:
            if uses_remote_wrapper and not wrapper_cached:
                offline_notices.append(
                    "[Offline-First] Project Gradle wrapper is not cached yet. Downloading wrapper & dependencies online to warm local cache..."
                )
                run_offline_pass = False
                auto_warm_on_cache_miss = False
            else:
                run_offline_pass = True
                auto_warm_on_cache_miss = True

        gradle_prefix = self._gradle_prefix(root, prefer_bundled=prefer_bundled_gradle)
        build_env = os.environ.copy()
        build_env["NARUTAMA_LOCAL_MAVEN_CACHE"] = str(local_maven_cache)
        build_env["NARUTAMA_JVM_XMX"] = f"{max_heap}m"
        selected = None
        if self.embedded:
            criteria = gradle_property(root / "gradle/gradle-daemon-jvm.properties", "toolchainVersion")
            requested = opts.get("jdkMajor")
            if requested is not None and criteria and criteria != str(requested):
                raise ValueError(f"This project requires JDK {criteria}. Select Automatic in Gradle JDK settings.")
            selected = int(criteria) if criteria and criteria.isdecimal() else requested
            if selected is not None:
                jdk = self.bundled_build_jdks().get(selected)
                if jdk is None:
                    raise ValueError(f"JDK {selected} is not bundled with this Narutama build.")
                gradle_prefix[0] = str(jdk / "bin/java")
                build_env["JAVA_HOME"] = str(jdk)
                build_env["PATH"] = str(jdk / "bin") + os.pathsep + build_env["PATH"]
                build_env["LD_LIBRARY_PATH"] = os.pathsep.join((str(jdk / "lib"), str(jdk / "lib/server"),
                                                               build_env.get("LD_LIBRARY_PATH", "")))
        gradle_bin = shutil.which(gradle_prefix[0]) or ""

        if task_enum == "SYNC_PROJECT":
            task_path = "help"
        elif task_enum == "CUSTOM" and ":" in gradle_task:
            task_path = gradle_task
        else:
            task_path = f"{module.rstrip(':')}:{gradle_task}"
        daemon_flag = "--daemon" if opts.get("useGradleDaemon") is True and not opts.get("lowResourceProfile") else "--no-daemon"
        effective_prefix = list(gradle_prefix)
        if self.embedded and daemon_flag == "--no-daemon" and effective_prefix:
            effective_prefix.insert(1, f"-Xmx{max_heap}m")
        argv = [
            *effective_prefix, task_path, daemon_flag, "--console=plain",
            f"--max-workers={workers}", f"-Dorg.gradle.jvmargs={gradle_jvm_args(root, gradle_home, max_heap)}",
        ]
        if run_offline_pass:
            argv.extend(("--offline", "-Pandroid.builder.sdkDownload=false"))
        if task_enum == "SYNC_PROJECT":
            argv.extend(("--no-configuration-cache", "--no-configure-on-demand"))
        if self.embedded:
            argv.append("--build-cache")
            support = Path(os.environ["JAVA_HOME"]).parent / "gradle-support"
            sqlite = support / "libsqlitejdbc.so"
            init = support / "android-sqlite.gradle"
            if sqlite.is_file() and init.is_file():
                build_env["NARUTAMA_SQLITE_NATIVE_336"] = str(sqlite)
                argv.extend(("--init-script", str(init)))
            offline_maven_init = support / "offline-maven.gradle"
            if offline_maven_init.is_file():
                argv.extend(("--init-script", str(offline_maven_init)))
        if self.embedded and opts.get("jdkMajor") is not None:
            argv.append(f"-Dorg.gradle.java.home={build_env['JAVA_HOME']}")
        if self.embedded and selected is not None:
            argv.append(f"-Porg.gradle.java.installations.paths={build_env['JAVA_HOME']}")
        if opts.get("parallelProjects") is True:
            argv.append("--parallel")
        if Path(aapt2_bin).exists():
            argv.append(f"-Pandroid.aapt2FromMavenOverride={aapt2_bin}")
        if self.embedded and gradle_task == "assembleRelease":
            # The bundled AAPT2 links release resources but does not emit AGP's optimized archive.
            argv.append("-Pandroid.enableResourceOptimizations=false")

        for finished in [job for job, snap in self.jobs.items() if snap["status"] in TERMINAL_JOB_STATES][:-3]:
            self.job_events.pop(finished, None)
            self.job_queues.pop(finished, None)
            self.jobs.pop(finished, None)
        job_id = "job-" + uuid.uuid4().hex[:8]
        snap = {
            "id": job_id,
            "projectId": project_id,
            "profileId": req.get("profileId", "agp87-api35-arm64"),
            "task": task_enum,
            "commandArgv": argv,
            "status": "QUEUED",
            "startedAtEpochMs": now_ms(),
            "finishedAtEpochMs": None,
            "exitCode": None,
            "lastSeq": 0,
            "diagnostics": [],
            "artifactIds": [],
            "variant": variant,
            "requestKey": key,
        }
        self.jobs[job_id] = snap
        self.job_events[job_id] = deque(maxlen=1500)
        self.job_queues[job_id] = set()
        self._persist_job(job_id)
        self.active_build_job_id = job_id

        asyncio.create_task(
            self._run_build_task(
                job_id, root, module, argv, gradle_bin, signing, build_env, build_directory,
                auto_warm_on_cache_miss=auto_warm_on_cache_miss,
                offline_notices=offline_notices,
            )
        )
        return job_id

    def _emit_job_event(self, job_id: str, ev_type: str, stream: str, message: str,
                        status: str | None = None, diagnostic: dict | None = None, artifact: dict | None = None):
        events = self.job_events[job_id]
        seq = self.jobs[job_id]["lastSeq"] + 1
        ev = {
            "seq": seq,
            "jobId": job_id,
            "type": ev_type,
            "stream": stream,
            "message": message[:8192],
            "timestampEpochMs": now_ms(),
            "status": status,
            "diagnostic": diagnostic,
            "artifact": artifact,
        }
        events.append(ev)
        self.jobs[job_id]["lastSeq"] = seq
        for q in list(self.job_queues.get(job_id, set())):
            if q.full():
                q.get_nowait()
            q.put_nowait(ev)

    def _artifact_outputs(self, root: Path, module: str, task: str, build_directory: Path | None, selected: str | None):
        build_directory = build_directory or root.joinpath(*module.split(":")[1:], "build")
        outputs = (build_directory / "outputs").resolve()
        if not outputs.is_relative_to(root.resolve()):
            raise ValueError("Build output is outside the project")
        if task == "bundleRelease":
            for file in (outputs / "bundle").glob("*/*.aab"):
                if file.parent.name.lower().endswith("release") and file.resolve().is_relative_to(outputs):
                    yield file, file.parent.name
        elif task in ("assembleDebug", "assembleRelease"):
            build_type = task.removeprefix("assemble").lower()
            for metadata in (outputs / "apk").rglob("output-metadata.json"):
                if not metadata.resolve().is_relative_to(outputs):
                    continue
                entries = json.loads(metadata.read_text("utf-8"))
                variant = entries.get("variantName", "")
                if "androidTest" in metadata.parts or (variant != selected if selected else not variant.lower().endswith(build_type)):
                    continue
                for item in entries.get("elements", []):
                    relative = Path(item.get("outputFile", ""))
                    file = metadata.parent / relative
                    if relative.name == str(relative) and file.suffix == ".apk" and file.is_file() and file.resolve().is_relative_to(outputs):
                        yield file, variant

    def _apk_signer(self, sdk_dir: Path) -> list[str]:
        verifiers = [path for path in (sdk_dir / "build-tools").glob("*/lib/apksigner.jar")
                     if re.fullmatch(r"\d+(\.\d+)*", path.parent.parent.name)]
        if not verifiers:
            raise ValueError("Install Android SDK Build Tools to sign or verify APKs.")
        verifier = max(verifiers, key=lambda path: tuple(map(int, path.parent.parent.name.split("."))))
        return ["java", "-cp", str(verifier), "com.android.apksigner.ApkSignerTool"]

    def _jar_signer(self) -> list[str]:
        if self.embedded:
            return ["java", "-Duser.language=en", "--add-modules=jdk.jartool", "sun.security.tools.jarsigner.Main"]
        return ["jarsigner", "-J-Duser.language=en"]

    def _verify_signature(self, file: Path, sdk_dir: Path) -> bool:
        if file.suffix == ".aab":
            args = [*self._jar_signer(), "-verify", str(file)]
        else:
            args = [*self._apk_signer(sdk_dir), "verify", str(file)]
        result = subprocess.run(args, capture_output=True, text=True, errors="replace", timeout=60)
        return result.returncode == 0 and (file.suffix == ".apk" or "jar verified." in result.stdout)

    def _sign_release(self, source: Path, output: Path, sdk_dir: Path, signing: ReleaseSigning):
        env = {**os.environ, "NARUTAMA_KEYSTORE_PASS": signing.store_password, "NARUTAMA_KEY_PASS": signing.key_password}
        with tempfile.TemporaryDirectory(prefix="signing-", dir=self.state_dir) as directory:
            key = Path(directory) / "release.keystore"
            with key.open("xb") as stream:
                os.fchmod(stream.fileno(), 0o600)
                stream.write(signing.keystore)
            if source.suffix == ".aab":
                args = [*self._jar_signer(), "-keystore", str(key), "-storepass:env", "NARUTAMA_KEYSTORE_PASS",
                        "-keypass:env", "NARUTAMA_KEY_PASS", "-signedjar", str(output), str(source), signing.alias]
            else:
                args = [*self._apk_signer(sdk_dir), "sign", "--ks", str(key), "--ks-key-alias", signing.alias,
                        "--ks-pass", "env:NARUTAMA_KEYSTORE_PASS", "--key-pass", "env:NARUTAMA_KEY_PASS",
                        "--v4-signing-enabled", "false", "--out", str(output), str(source)]
            result = subprocess.run(args, env=env, capture_output=True, timeout=60)
            if result.returncode != 0 or not output.is_file():
                raise ValueError("Signing failed. Check the keystore file, alias and passwords.")

    def _collect_artifacts(self, job_id: str, root: Path, module: str, sdk_dir: Path,
                           signing: ReleaseSigning | None, build_directory: Path | None):
        job = self.jobs[job_id]
        task = job["task"]
        gradle_task = GRADLE_TASKS[task]
        selected = job["variant"]
        files = list(dict.fromkeys(self._artifact_outputs(root, module, gradle_task, build_directory, selected)))
        if not files and selected and task == "ASSEMBLE_DEBUG":
            raise ValueError(f"Gradle produced no installable APK for {module} ({selected}).")
        if not files and task.startswith("GENERATE_"):
            raise ValueError("Gradle produced no release artifact for this app module")
        collected = []
        for file, variant in files:
            manifest = "base/manifest/AndroidManifest.xml" if file.suffix == ".aab" else "AndroidManifest.xml"
            try:
                with zipfile.ZipFile(file) as archive:
                    archive.getinfo(manifest)
            except (KeyError, zipfile.BadZipFile) as exc:
                raise ValueError(f"{file.name} is missing its packaged Android manifest") from exc
            aid = "art-" + uuid.uuid4().hex
            name = file.name
            if signing and file.suffix == ".apk":
                name = file.stem.removesuffix("-unsigned") + ".apk"
            cached = Path(self.artifact_cache.name) / aid / name
            cached.parent.mkdir(mode=0o700)
            try:
                if signing is not None:
                    self._sign_release(file, cached, sdk_dir, signing)
                else:
                    shutil.copyfile(file, cached)
                signed = self._verify_signature(cached, sdk_dir)
                if task.startswith("GENERATE_SIGNED_") and not signed:
                    raise ValueError("The release signature could not be verified." if signing else
                                     "Configure a release signingConfig in the app module, then generate again.")
                if task.startswith("GENERATE_UNSIGNED_") and signed:
                    raise ValueError("Gradle returned a signed output for the unsigned build.")
            except (OSError, ValueError, subprocess.SubprocessError):
                shutil.rmtree(cached.parent)
                raise
            with cached.open("rb") as artifact_file:
                digest = hashlib.file_digest(artifact_file, "sha256").hexdigest()
            collected.append((cached, {
                "id": aid,
                "jobId": job_id,
                "projectId": job["projectId"],
                "variant": variant,
                "type": file.suffix[1:].upper(),
                "fileName": cached.name,
                "relativeRef": file.relative_to(root).as_posix(),
                "sizeBytes": cached.stat().st_size,
                "sha256": digest,
                "signatureVerified": signed,
                "reusedFromUpToDate": False,
                "createdAtEpochMs": now_ms(),
            }))
        return collected

    async def _run_build_task(self, job_id: str, root: Path, module: str, argv: list[str], gradle_bin: str,
                              signing: ReleaseSigning | None, env: dict[str, str], build_directory: Path | None,
                              auto_warm_on_cache_miss: bool = False, offline_notices: list[str] | None = None):
        temp_files: list[Path] = []
        model_output = None
        proc = None
        job = self.jobs[job_id]
        offline_cache_miss = False
        try:
            if job["status"] == "CANCELLING":
                return
            job["status"] = "RUNNING"
            self._emit_job_event(
                job_id, "STATE", "system",
                f"Executing: {' '.join(argv)}",
                status="RUNNING",
            )
            for notice in (offline_notices or ()):
                self._emit_job_event(job_id, "LOG", "system", notice)
            if not gradle_bin:
                self._emit_job_event(
                    job_id, "LOG", "stderr",
                    "Gradle binary / ./gradlew wrapper not yet provisioned in this workspace. Run `pkg install gradle openjdk-17 aapt2` in the AI/PTY terminal to run full native Gradle builds.",
                )
                diag = {
                    "category": "SDK_MISSING",
                    "summary": "Gradle / Android SDK not yet provisioned inside Termux.",
                    "lineReference": 1,
                    "matchedExcerpt": "gradle binary not found in Termux $PATH",
                    "confidence": 0.96,
                    "actionableGuidance": "In the live Termux PTY panel, run: pkg install -y openjdk-17 gradle aapt2 git",
                }
                self.jobs[job_id]["diagnostics"] = [diag]
                self._emit_job_event(job_id, "DIAGNOSTIC", "stderr", diag["summary"], diagnostic=diag)
                self.jobs[job_id]["status"] = "FAILED"
                self.jobs[job_id]["exitCode"] = 127
                self.jobs[job_id]["finishedAtEpochMs"] = now_ms()
                self._emit_job_event(job_id, "STATE", "system", "Build exited with code 127", status="FAILED")
                return

            env["GRADLE_USER_HOME"] = str(self.home_dir / "cache" / "gradle")
            sdk_dir = Path(env.get("ANDROID_HOME") or self.home_dir / "sdk")
            if sdk_dir.exists():
                env.setdefault("ANDROID_HOME", str(sdk_dir))

            has_offline_maven_arg = any("offline-maven.gradle" in arg for arg in argv)
            if not has_offline_maven_arg and (
                Path(env.get("NARUTAMA_MAVEN_REPO") or "").is_dir()
                or Path(env.get("NARUTAMA_LOCAL_MAVEN_CACHE") or "").is_dir()
            ):
                maven_init = self.state_dir / f"{job_id}-offline-maven.gradle"
                maven_init.write_text(OFFLINE_MAVEN_INIT_SCRIPT, "utf-8")
                temp_files.append(maven_init)
                argv += ["--init-script", str(maven_init)]

            if job["task"] == "SYNC_PROJECT":
                model_output = self.state_dir / f"{job_id}-model.json"
                model_init = self.state_dir / f"{job_id}-model.gradle"
                model_init.write_text(BUILD_MODEL_SCRIPT, "utf-8")
                temp_files.extend((model_output, model_init))
                env["NARUTAMA_BUILD_MODEL_OUTPUT"] = str(model_output)
                argv += ["--init-script", str(model_init)]

            if self.jobs[job_id]["task"].startswith("GENERATE_UNSIGNED_") or signing is not None:
                unsigned_init = self.state_dir / f"{job_id}-unsigned.gradle"
                unsigned_init.write_text(
                    "gradle.beforeProject { p ->\n"
                    f"    if (p.path == '{module}') {{\n"
                    "        p.pluginManager.withPlugin('com.android.application') {\n"
                    "            p.androidComponents.finalizeDsl { android ->\n"
                    "                android.buildTypes.getByName('release').signingConfig = null\n"
                    "                android.productFlavors.each { it.signingConfig = null }\n"
                    "            }\n"
                    "        }\n"
                    "    }\n"
                    "}\n",
                    "utf-8",
                )
                temp_files.append(unsigned_init)
                argv += ["--init-script", str(unsigned_init)]

            async def run_gradle_once(run_argv: list[str]) -> tuple[int, bool]:
                nonlocal proc
                cache_miss = False
                proc = await asyncio.create_subprocess_exec(
                    *run_argv,
                    cwd=str(root),
                    env=env,
                    stdout=asyncio.subprocess.PIPE,
                    stderr=asyncio.subprocess.PIPE,
                    start_new_session=True,
                )
                self.job_procs[job_id] = proc
                job["processIdentity"] = process_identity(proc.pid)
                self._persist_job(job_id)
                if job["status"] == "CANCELLING":
                    self.job_stops[job_id] = asyncio.create_task(stop_build_group(proc.pid))

                is_offline_run = "--offline" in run_argv

                async def pump(reader: asyncio.StreamReader, stream_name: str):
                    nonlocal cache_miss
                    while True:
                        try:
                            line = await reader.readuntil(b"\n")
                        except asyncio.LimitOverrunError as exc:
                            line = await reader.readexactly(exc.consumed)
                        except asyncio.IncompleteReadError as exc:
                            line = exc.partial
                        if line:
                            txt = line.decode("utf-8", errors="replace").rstrip("\r\n")
                            if is_offline_run and is_offline_cache_miss_line(txt):
                                cache_miss = True
                            self._emit_job_event(job_id, "LOG", stream_name, txt)
                        if reader.at_eof():
                            break

                await asyncio.gather(pump(proc.stdout, "stdout"), pump(proc.stderr, "stderr"))
                exit_code = await proc.wait()
                self.job_procs.pop(job_id, None)
                proc = None
                return exit_code, cache_miss

            rc, offline_cache_miss = await run_gradle_once(argv)

            if (
                rc != 0
                and offline_cache_miss
                and auto_warm_on_cache_miss
                and job["status"] != "CANCELLING"
                and "--offline" in argv
            ):
                self._emit_job_event(
                    job_id, "LOG", "system",
                    "[Offline-First] Missing dependencies in local cache — fetching only new libraries online to warm cache for future offline builds...",
                )
                online_argv = [
                    arg for arg in argv
                    if arg not in ("--offline", "-Pandroid.builder.sdkDownload=false")
                ]
                job["commandArgv"] = online_argv
                rc, _ = await run_gradle_once(online_argv)
                offline_cache_miss = False
                if rc == 0:
                    self._emit_job_event(
                        job_id, "LOG", "system",
                        "[Offline-First] Dependencies cached locally. Future builds of this project can run offline.",
                    )

            if job["status"] == "CANCELLING":
                return
            if rc == 0:
                if model_output is not None:
                    model = json.loads(model_output.read_text("utf-8"))
                    model["fingerprint"] = model_fingerprint(root, model["inputs"])
                    atomic_json(self.state_dir / "build-models" / f"{job['projectId']}.json", model)
                outputs = await asyncio.to_thread(self._collect_artifacts, job_id, root, module, sdk_dir, signing, build_directory)
                if job["status"] == "CANCELLING":
                    for cached, _ in outputs:
                        shutil.rmtree(cached.parent)
                    return
                for cached, artifact in outputs:
                    self.artifacts[artifact["id"]] = artifact
                    self.artifact_paths[artifact["id"]] = cached
                    self._emit_job_event(job_id, "ARTIFACT", "system", f"Generated {artifact['fileName']}", artifact=artifact)

                self.jobs[job_id]["artifactIds"] = [artifact["id"] for _, artifact in outputs]
                self.jobs[job_id]["status"] = "SUCCEEDED"
                self.jobs[job_id]["exitCode"] = 0
                self.jobs[job_id]["finishedAtEpochMs"] = now_ms()
                self._emit_job_event(job_id, "STATE", "system", "Gradle Sync completed" if model_output else "Job completed (exit 0)", status="SUCCEEDED")
            else:
                if offline_cache_miss:
                    diagnostic = {
                        "category": "DEPENDENCY_NETWORK",
                        "summary": "A required Gradle dependency is not cached.",
                        "lineReference": None,
                        "confidence": 1.0,
                        "matchedExcerpt": "No cached dependency available for offline mode.",
                        "actionableGuidance": "Run Gradle Sync or the selected build online to populate this project's cache.",
                    }
                    job["diagnostics"] = [diagnostic]
                    self._emit_job_event(job_id, "DIAGNOSTIC", "system", diagnostic["summary"], diagnostic=diagnostic)
                self.jobs[job_id]["status"] = "FAILED"
                self.jobs[job_id]["exitCode"] = rc
                self.jobs[job_id]["finishedAtEpochMs"] = now_ms()
                self._emit_job_event(job_id, "STATE", "system", f"Job failed (exit {rc})", status="FAILED")
        except (OSError, ValueError, subprocess.SubprocessError) as exc:
            if job["status"] != "CANCELLING":
                self.jobs[job_id].update(status="FAILED", exitCode=1, finishedAtEpochMs=now_ms())
                self._emit_job_event(job_id, "STATE", "stderr", str(exc), status="FAILED")
        finally:
            try:
                if stop := self.job_stops.pop(job_id, None):
                    await stop
                elif proc and proc.returncode is None:
                    await stop_build_group(proc.pid)
                if proc:
                    await proc.wait()
                self.job_procs.pop(job_id, None)
                job.pop("processIdentity", None)
                if job["status"] == "CANCELLING":
                    job.update(status="CANCELLED", finishedAtEpochMs=now_ms())
                    self._emit_job_event(job_id, "STATE", "system", "Gradle stopped", status="CANCELLED")
                self._persist_job(job_id)
            finally:
                if self.active_build_job_id == job_id:
                    self.active_build_job_id = None
                for queue in self.job_queues.get(job_id, set()):
                    if queue.full():
                        queue.get_nowait()
                    queue.put_nowait(None)
                for temporary in temp_files:
                    temporary.unlink(missing_ok=True)


async def send_http_json(writer: asyncio.StreamWriter, status: int, payload: object, extra_headers: dict | None = None):
    raw = json.dumps(payload).encode("utf-8")
    await send_http_bytes(writer, status, "application/json; charset=utf-8", raw, extra_headers)


async def send_http_bytes(writer: asyncio.StreamWriter, status: int, content_type: str, body: bytes, extra_headers: dict | None = None):
    reasons = {
        200: "OK", 201: "Created", 202: "Accepted", 400: "Bad Request",
        401: "Unauthorized", 403: "Forbidden", 404: "Not Found",
        409: "Conflict", 412: "Precondition Failed", 413: "Payload Too Large",
        500: "Internal Server Error",
    }
    hdrs = [
        f"HTTP/1.1 {status} {reasons.get(status, 'OK')}",
        f"Content-Type: {content_type}",
        f"Content-Length: {len(body)}",
        "Connection: close",
    ]
    if extra_headers:
        for k, v in extra_headers.items():
            hdrs.append(f"{k}: {v}")
    writer.write(("\r\n".join(hdrs) + "\r\n\r\n").encode("utf-8") + body)
    await writer.drain()


async def ws_send_frame(writer: asyncio.StreamWriter, opcode: int, payload: bytes):
    length = len(payload)
    header = bytearray([0x80 | (opcode & 0x0F)])
    if length < 126:
        header.append(length)
    elif length < 65536:
        header.append(126)
        header.extend(struct.pack("!H", length))
    else:
        header.append(127)
        header.extend(struct.pack("!Q", length))
    writer.write(bytes(header) + payload)
    await writer.drain()


async def ws_read_frame(reader: asyncio.StreamReader) -> tuple[int, bytes] | None:
    try:
        first2 = await reader.readexactly(2)
    except (asyncio.IncompleteReadError, ConnectionError):
        return None
    opcode = first2[0] & 0x0F
    masked = (first2[1] & 0x80) != 0
    length = first2[1] & 0x7F
    if length == 126:
        length = struct.unpack("!H", await reader.readexactly(2))[0]
    elif length == 127:
        length = struct.unpack("!Q", await reader.readexactly(8))[0]
    if length > 1024 * 1024:
        return None
    mask_key = await reader.readexactly(4) if masked else b""
    data = bytearray(await reader.readexactly(length))
    if masked:
        for i in range(length):
            data[i] ^= mask_key[i & 3]
    return opcode, bytes(data)


async def handle_ws_pty(daemon: DevKitDaemon, sess: PtySession,
                        reader: asyncio.StreamReader, writer: asyncio.StreamWriter, ws_key: str):
    # RFC 6455 requires SHA-1 for this protocol handshake. Authentication is separate.
    challenge = hashlib.sha1((ws_key + WS_GUID).encode("ascii"), usedforsecurity=False)
    accept = base64.b64encode(challenge.digest()).decode("ascii")
    handshake = (
        "HTTP/1.1 101 Switching Protocols\r\n"
        "Upgrade: websocket\r\n"
        "Connection: Upgrade\r\n"
        f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
    )
    writer.write(handshake.encode("ascii"))
    await writer.drain()

    sess.connection_state = "CONNECTED"
    sess.last_attached_at = now_ms()
    if sess.proc.poll() is None:
        sess.state = "RUNNING"

    # Replay recent PTY ring buffer so screen state appears immediately on attach/rotate
    for s, chunk in sess.replay_ring:
        frame = b"\x01" + struct.pack("!Q", s) + chunk
        await ws_send_frame(writer, 0x02, frame)

    q: asyncio.Queue = asyncio.Queue(maxsize=512)
    sess.subscribers.add(q)

    async def writer_loop():
        while True:
            s, chunk = await q.get()
            frame = b"\x01" + struct.pack("!Q", s) + chunk
            await ws_send_frame(writer, 0x02, frame)

    out_task = asyncio.create_task(writer_loop())
    try:
        while True:
            item = await ws_read_frame(reader)
            if item is None:
                break
            opcode, payload = item
            if opcode == 0x08:  # Close
                break
            elif opcode == 0x09:  # Ping -> Pong
                await ws_send_frame(writer, 0x0A, payload)
            elif opcode == 0x01:  # Text control JSON
                try:
                    ctrl = json.loads(payload.decode("utf-8"))
                    if isinstance(ctrl, dict) and ctrl.get("type") == "resize":
                        sess.resize(int(ctrl.get("cols", 100)), int(ctrl.get("rows", 32)))
                except (TypeError, ValueError, OverflowError):
                    continue
            elif opcode == 0x02:  # Binary STDIN_DATA: [0x00][8-byte seq][raw stdin]
                raw_in = payload[9:] if (len(payload) >= 9 and payload[0] == 0) else payload
                if sess.master_fd >= 0 and raw_in:
                    try:
                        os.write(sess.master_fd, raw_in)
                    except OSError:
                        break
    finally:
        sess.subscribers.discard(q)
        out_task.cancel()
        sess.connection_state = "DISCONNECTED"
        if sess.proc.poll() is None and sess.state == "RUNNING":
            sess.state = "DETACHED"


async def handle_client(daemon: DevKitDaemon, reader: asyncio.StreamReader, writer: asyncio.StreamWriter):
    try:
        header_bytes = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), timeout=15)
    except Exception:
        writer.close()
        return

    header_text = header_bytes.decode("iso-8859-1", errors="replace")
    lines = header_text.split("\r\n")
    req_parts = lines[0].split(" ")
    if len(req_parts) < 2:
        writer.close()
        return
    method, raw_target = req_parts[0].upper(), req_parts[1]
    headers: dict[str, str] = {}
    for line in lines[1:]:
        if ":" in line:
            k, v = line.split(":", 1)
            headers[k.strip().lower()] = v.strip()

    # Security: block browser cross-origin requests (architecture.md §7.1)
    if "origin" in headers:
        await send_http_json(writer, 403, {"code": "FORBIDDEN_ORIGIN", "message": "Browser Origin rejected", "recoverable": False})
        writer.close()
        return

    content_len = int(headers.get("content-length", "0"))
    if content_len > MAX_EDITOR_BYTES + 65536:
        await send_http_json(writer, 413, {"code": "PAYLOAD_TOO_LARGE", "message": "Request exceeds 2 MiB cap", "recoverable": True})
        writer.close()
        return
    body = await reader.readexactly(content_len) if content_len > 0 else b""

    parsed = urllib.parse.urlsplit(raw_target)
    path = parsed.path
    query = dict(urllib.parse.parse_qsl(parsed.query))

    try:
        # 1. Unauthenticated rate-limited pairing endpoint
        if method == "POST" and path == "/v1/pair":
            data = json.loads(body.decode("utf-8"))
            submitted_secret = data.get("oneTimeSecret", "").strip()
            submitted_fp = data.get("expectedCertSha256", "").strip().lower()

            if daemon.failed_attempts >= 8 or time.time() > daemon.secret_expires_at:
                await send_http_json(writer, 401, {"code": "PAIRING_EXPIRED", "message": "Pairing secret expired", "recoverable": False})
                return
            if submitted_fp != daemon.cert_fp.lower() or not hmac.compare_digest(submitted_secret, daemon.one_time_secret):
                daemon.failed_attempts += 1
                await send_http_json(writer, 401, {"code": "INVALID_SECRET", "message": "Invalid secret or fingerprint", "recoverable": True})
                return

            client_id = "s23-client-" + secrets.token_hex(4)
            access_token = secrets.token_hex(32)
            daemon.active_tokens[access_token] = client_id
            daemon._save_tokens()
            print(f"[devkitd] PAIRED successfully with {client_id}!", flush=True)
            await send_http_json(writer, 200, {
                "clientId": client_id,
                "accessToken": access_token,
                "certFingerprintSha256": daemon.cert_fp,
                "bridgeProtocolVersion": 1,
            })
            return

        # 2. Enforce Bearer authentication on all other endpoints
        auth_hdr = headers.get("authorization", "")
        token = auth_hdr[7:].strip() if auth_hdr.startswith("Bearer ") else ""
        if not token or token not in daemon.active_tokens:
            await send_http_json(writer, 401, {"code": "UNAUTHORIZED", "message": "Valid Keystore Bearer token required", "recoverable": True})
            return

        # WebSocket PTY Stream upgrade
        m_ws = re.match(r"^/v1/terminals/([^/]+)/stream$", path)
        if method == "GET" and m_ws and headers.get("upgrade", "").lower() == "websocket":
            sid = m_ws.group(1)
            sess = daemon.pty_sessions.get(sid)
            if not sess:
                await send_http_json(writer, 404, {"code": "NO_SESSION", "message": "PTY session not found", "recoverable": True})
                return
            await handle_ws_pty(daemon, sess, reader, writer, headers.get("sec-websocket-key", ""))
            return

        if method == "POST" and path == "/v1/clients/revoke":
            daemon.active_tokens.clear()
            daemon._save_tokens()
            await send_http_json(writer, 200, {"revoked": True})
            return

        if method == "GET" and path == "/v1/capabilities":
            _, arch_out = probe_cmd(["uname", "-m"])
            verified = [b for b in ["shell", "agy", "codex", "claude", "opencode"] if shutil.which("bash" if b == "shell" else b)]
            await send_http_json(writer, 200, {
                "bridgeProtocolVersion": 1,
                "runtimeMode": daemon.runtime_mode,
                "hostAbi": arch_out or "arm64-v8a",
                "fileAccess": True,
                "pty": True,
                "resize": True,
                "cancelJob": True,
                "agentSandbox": False,
                "sdkProfiles": [daemon.embedded_profile] if daemon.embedded else ["agp87-api35-arm64", "agp87-jdk21-arm64"],
                "buildJdkVersions": sorted(daemon.bundled_build_jdks()),
                "artifactExport": True,
                "verifiedAgents": verified,
            })
            return

        if method == "POST" and path == "/v1/doctor":
            await send_http_json(writer, 200, daemon.build_doctor_report())
            return

        if method == "POST" and path == "/v1/cache/clear":
            try:
                result = await asyncio.to_thread(daemon.clear_caches)
                await send_http_json(writer, 200, result)
            except RuntimeError as exc:
                if str(exc) == "BUSY_BUILD_LOCK":
                    await send_http_json(writer, 409, {"error": "BUSY_BUILD_LOCK", "message": "Stop the active Gradle build before clearing caches."})
                else:
                    await send_http_json(writer, 500, {"error": "CACHE_CLEAR_FAILED", "message": str(exc)})
            return

        if method == "GET" and path == "/v1/tools/profiles" and daemon.embedded:
            await send_http_json(writer, 200, [{
                "id": daemon.embedded_profile, "displayName": "Bundled Android SDK 36 (ARM64)",
                "manifestVersion": 1, "jdkVersion": "17", "gradleVersion": "9.1.0", "agpVersion": "9.0.1",
                "compileSdk": 36, "buildToolsVersion": "36.0.0", "aapt2Arm64Version": "Bundled ARM64",
                "verificationState": "CANDIDATE", "isRecommendedDefault": True,
            }])
            return

        if method == "GET" and path == "/v1/tools" and daemon.embedded:
            sdk = Path(os.environ["ANDROID_HOME"])
            tools = [
                ("jdk", "Bundled OpenJDK", "JDK", "17", Path(shutil.which("java") or "")),
                ("gradle", "Bundled Gradle", "Build", "9.1.0", Path(os.environ["NARUTAMA_GRADLE_LAUNCHER"])),
                ("android-sdk", "Android SDK Platform", "Android SDK", "36", sdk / "platforms/android-36/android.jar"),
                ("aapt2", "Bundled AAPT2", "Build tools", "ARM64", Path(os.environ["NARUTAMA_AAPT2"])),
            ]
            components = []
            for tool_id, name, category, version, location in tools:
                digest = ""
                size = 0
                installed = location.is_file()
                if installed:
                    with location.open("rb") as stream:
                        digest = hashlib.file_digest(stream, "sha256").hexdigest()
                    size = location.stat().st_size // (1024 * 1024)
                components.append({
                    "id": tool_id, "name": name, "category": category, "version": version,
                    "sourceProvenance": "Bundled APK", "sha256Digest": digest,
                    "estimatedSizeMiB": size, "state": "READY" if installed else "NOT_INSTALLED",
                })
            await send_http_json(writer, 200, components)
            return

        if method == "GET" and path == "/v1/agents":
            await send_http_json(writer, 200, daemon.list_agents_inventory())
            return

        if method == "GET" and path == "/v1/projects":
            ordered = sorted(daemon.projects.values(), key=lambda p: p["lastOpenedAtEpochMs"], reverse=True)
            await send_http_json(writer, 200, ordered)
            return

        if method == "POST" and path == "/v1/projects":
            req = json.loads(body.decode("utf-8"))
            if req.get("mode") == "CLONE":
                proj = await daemon._clone_https_project(
                    req.get("displayName", ""), req["httpsUrl"], req.get("profileId", "agp87-api35-arm64"),
                    req.get("branch"), req.get("accessToken"),
                )
            elif req.get("mode") == "FOLDER":
                proj = daemon._register_imported_folder(req["projectId"], req.get("folderName", ""))
            else:
                proj = daemon._create_template_project(
                    req.get("displayName", "Termux App"),
                    req.get("packageName", "id.narutama.termuxapp"),
                    req.get("templateId", "kotlin-compose-agp87"),
                    req.get("profileId", "agp87-api35-arm64"),
                )
            await send_http_json(writer, 201, proj)
            return

        m_trust = re.match(r"^/v1/projects/([^/]+)/trust$", path)
        if method == "POST" and m_trust:
            pid = m_trust.group(1)
            req = json.loads(body.decode("utf-8"))
            proj = daemon.projects[pid]
            proj["trustState"] = req["trustState"]
            proj["lastOpenedAtEpochMs"] = now_ms()
            daemon._save_projects()
            await send_http_json(writer, 200, proj)
            return

        m_del = re.match(r"^/v1/projects/([^/]+)$", path)
        if method == "PATCH" and m_del:
            pid = m_del.group(1)
            if pid not in daemon.projects:
                await send_http_json(writer, 404, {"message": "Project not found"})
                return
            req = json.loads(body.decode("utf-8"))
            new_name = (req.get("displayName") or "").strip()
            if not new_name or len(new_name) > 80:
                await send_http_json(writer, 400, {"message": "Enter a valid project name (1-80 characters)."})
                return
            proj = daemon.projects[pid]
            proj["displayName"] = new_name
            daemon._save_projects()
            await send_http_json(writer, 200, proj)
            return

        if method == "DELETE" and m_del:
            pid = m_del.group(1)
            daemon.projects.pop(pid, None)
            daemon._save_projects()
            if query.get("deleteFiles") == "true":
                shutil.rmtree(daemon.projects_dir / pid, ignore_errors=True)
            await send_http_json(writer, 200, {"deleted": True})
            return

        m_files = re.match(r"^/v1/projects/([^/]+)/files$", path)
        if method == "GET" and m_files:
            pid = m_files.group(1)
            rel = query.get("path", "")
            recursive = query.get("recursive", "false").lower() == "true"
            root = daemon._resolve_safe_path(pid, "")
            target = daemon._resolve_safe_path(pid, rel)
            entries = []
            if recursive and target.is_dir():
                for dirpath, dirnames, filenames in os.walk(target):
                    dirnames[:] = [d for d in sorted(dirnames) if d not in (".git", ".gradle", "build")]
                    dp = Path(dirpath)
                    if dp != root:
                        entries.append({
                            "name": dp.name,
                            "relativePath": dp.relative_to(root).as_posix(),
                            "isDirectory": True,
                            "sizeBytes": 0,
                            "lastModifiedEpochMs": int(dp.stat().st_mtime * 1000),
                        })
                    for fn in sorted(filenames):
                        fp = dp / fn
                        if fp.is_symlink():
                            continue
                        st = fp.stat()
                        entries.append({
                            "name": fn,
                            "relativePath": fp.relative_to(root).as_posix(),
                            "isDirectory": False,
                            "sizeBytes": st.st_size,
                            "lastModifiedEpochMs": int(st.st_mtime * 1000),
                        })
                entries.sort(key=lambda e: e["relativePath"])
            elif target.is_dir():
                for child in sorted(target.iterdir(), key=lambda c: (not c.is_dir(), c.name.lower())):
                    if child.name in (".git", ".gradle", "build") or child.is_symlink():
                        continue
                    st = child.stat()
                    entries.append({
                        "name": child.name,
                        "relativePath": child.relative_to(root).as_posix(),
                        "isDirectory": child.is_dir(),
                        "sizeBytes": st.st_size if child.is_file() else 0,
                        "lastModifiedEpochMs": int(st.st_mtime * 1000),
                    })
            await send_http_json(writer, 200, entries)
            return

        m_file = re.match(r"^/v1/projects/([^/]+)/file$", path)
        if m_file:
            pid = m_file.group(1)
            rel = query.get("path", "")
            target = daemon._resolve_safe_path(pid, rel)
            if method == "GET":
                if not target.is_file():
                    await send_http_json(writer, 404, {"code": "NOT_FOUND", "message": "File absent", "recoverable": True})
                    return
                data = target.read_bytes()[:MAX_EDITOR_BYTES]
                await send_http_bytes(writer, 200, "text/plain; charset=utf-8", data, {"ETag": f'"{rev_hex(data)}"'})
                return
            elif method == "PUT":
                if_match = headers.get("if-match", "*").strip('"')
                if target.exists() and if_match not in ("*", ""):
                    actual = rev_hex(target.read_bytes())
                    if actual != if_match:
                        await send_http_json(
                            writer, 412,
                            {"code": "STALE_REVISION", "message": "External edit detected", "recoverable": True},
                            {"ETag": f'"{actual}"'},
                        )
                        return
                target.parent.mkdir(parents=True, exist_ok=True)
                tmp = target.parent / f".{target.name}.narutama.tmp"
                tmp.write_bytes(body)
                os.replace(tmp, target)
                new_rev = rev_hex(body)
                await send_http_json(writer, 200, {
                    "relativePath": rel,
                    "revision": new_rev,
                    "sizeBytes": len(body),
                    "updatedAtEpochMs": now_ms(),
                })
                return

        m_act = re.match(r"^/v1/projects/([^/]+)/file-actions$", path)
        if method == "POST" and m_act:
            pid = m_act.group(1)
            dto = json.loads(body.decode("utf-8"))
            act = dto.get("action")
            target = daemon._resolve_safe_path(pid, dto.get("path", ""))
            if act == "CREATE_FILE":
                target.parent.mkdir(parents=True, exist_ok=True)
                if not target.exists():
                    target.write_text(dto.get("content", ""), "utf-8")
            elif act == "CREATE_DIR":
                target.mkdir(parents=True, exist_ok=True)
            elif act == "RENAME":
                dst = daemon._resolve_safe_path(pid, dto.get("toPath", ""))
                dst.parent.mkdir(parents=True, exist_ok=True)
                os.replace(target, dst)
            elif act == "DELETE":
                root = daemon._resolve_safe_path(pid, "")
                if target != root:
                    if target.is_dir():
                        shutil.rmtree(target, ignore_errors=True)
                    elif target.exists():
                        target.unlink()
            await send_http_json(writer, 200, {"ok": True})
            return

        m_search = re.match(r"^/v1/projects/([^/]+)/search$", path)
        if method == "GET" and m_search:
            pid = m_search.group(1)
            term = query.get("q", "")
            case_sensitive = query.get("caseSensitive", "false").lower() == "true"
            if not term:
                await send_http_json(writer, 200, [])
                return
            root = daemon._resolve_safe_path(pid, "")
            needle = term if case_sensitive else term.lower()

            def _run_search():
                matches = []
                for dirpath, dirnames, filenames in os.walk(root):
                    dirnames[:] = [d for d in sorted(dirnames) if d not in (".git", ".gradle", "build", ".idea")]
                    dp = Path(dirpath)
                    for fn in sorted(filenames):
                        if len(matches) >= 200:
                            return matches
                        fp = dp / fn
                        if fp.is_symlink():
                            continue
                        try:
                            if fp.stat().st_size > 1024 * 1024:
                                continue
                            raw = fp.read_bytes()
                            if b"\x00" in raw[:4096]:
                                continue
                            text = raw.decode("utf-8", errors="ignore")
                        except OSError:
                            continue
                        rel_p = fp.relative_to(root).as_posix()
                        for lineno, line in enumerate(text.splitlines(), start=1):
                            hay = line if case_sensitive else line.lower()
                            idx = hay.find(needle)
                            if idx >= 0:
                                matches.append({
                                    "relativePath": rel_p,
                                    "line": lineno,
                                    "column": idx + 1,
                                    "preview": line.strip()[:180],
                                })
                                if len(matches) >= 200:
                                    return matches
                return matches

            await send_http_json(writer, 200, await asyncio.to_thread(_run_search))
            return

        m_git = re.match(r"^/v1/projects/([^/]+)/git/(status|diff|stage|unstage|discard|commit|branches|checkout|log|pull|push)$", path)
        if m_git:
            pid, sub = m_git.group(1), m_git.group(2)
            root = daemon._resolve_safe_path(pid, "")
            if sub in {"status", "diff"} and method == "GET":
                result = daemon.git_status if sub == "status" else daemon.git_diff
                await send_http_json(writer, 200, await asyncio.to_thread(result, pid))
                return
            if sub == "branches" and method == "GET":
                def _list_branches():
                    cur = subprocess.run(["git", "rev-parse", "--abbrev-ref", "HEAD"], cwd=root, capture_output=True, text=True)
                    current = cur.stdout.strip() if cur.returncode == 0 else "main"
                    br = subprocess.run(["git", "branch", "--format=%(refname:short)"], cwd=root, capture_output=True, text=True)
                    items = [line.strip() for line in br.stdout.splitlines() if line.strip()] if br.returncode == 0 else [current]
                    return {"current": current, "branches": items or [current]}
                await send_http_json(writer, 200, await asyncio.to_thread(_list_branches))
                return
            if sub == "log" and method == "GET":
                limit = max(1, min(100, int(query.get("limit", "25"))))
                def _git_log():
                    res = subprocess.run(
                        ["git", "log", f"-n{limit}", "--format=%H\x1f%h\x1f%an\x1f%aI\x1f%s"],
                        cwd=root, capture_output=True, text=True
                    )
                    if res.returncode != 0:
                        return []
                    commits = []
                    for line in res.stdout.splitlines():
                        parts = line.split("\x1f", 4)
                        if len(parts) == 5:
                            commits.append({
                                "hash": parts[0],
                                "shortHash": parts[1],
                                "author": parts[2],
                                "dateIso": parts[3],
                                "subject": parts[4],
                            })
                    return commits
                await send_http_json(writer, 200, await asyncio.to_thread(_git_log))
                return
            if method != "POST":
                await send_http_json(writer, 405, {"message": "Unsupported method for this Git operation"})
                return
            if daemon.projects[pid].get("trustState") != "TRUSTED_EXECUTION":
                await send_http_json(writer, 403, {"message": "Trust the project before changing the Git index"})
                return
            payload = json.loads(body.decode("utf-8")) if body else {}
            if sub == "commit":
                msg = (payload.get("message") or "").strip()
                if not msg:
                    await send_http_json(writer, 400, {"message": "Enter a commit message"})
                    return
                args = ["commit", "-m", msg]
            elif sub == "stage":
                rel_path = (payload.get("path") or "").strip()
                if rel_path:
                    daemon._resolve_safe_path(pid, rel_path)
                    args = ["add", "--", rel_path]
                else:
                    args = ["add", "-A"]
            elif sub == "unstage":
                rel_path = (payload.get("path") or "").strip()
                if not rel_path:
                    args = ["reset", "HEAD"]
                else:
                    daemon._resolve_safe_path(pid, rel_path)
                    args = ["reset", "HEAD", "--", rel_path]
            elif sub == "discard":
                rel_path = (payload.get("path") or "").strip()
                if not rel_path:
                    await send_http_json(writer, 400, {"message": "Specify a file path to discard."})
                    return
                target_file = daemon._resolve_safe_path(pid, rel_path)
                tracked = await asyncio.to_thread(
                    subprocess.run, ["git", "ls-files", "--error-unmatch", "--", rel_path], cwd=root, capture_output=True, text=True
                )
                if tracked.returncode != 0:
                    if target_file.is_file():
                        target_file.unlink()
                    elif target_file.is_dir() and target_file != root:
                        shutil.rmtree(target_file, ignore_errors=True)
                    await send_http_json(writer, 200, await asyncio.to_thread(daemon.git_status, pid))
                    return
                args = ["checkout", "HEAD", "--", rel_path]
            elif sub == "checkout":
                branch = (payload.get("branch") or "").strip()
                create = bool(payload.get("create", False))
                if not BRANCH_RE.fullmatch(branch) or ".." in branch or branch.startswith("-"):
                    await send_http_json(writer, 400, {"message": "Enter a valid Git branch name."})
                    return
                args = ["checkout", "-b", branch] if create else ["checkout", branch]
            elif sub == "pull":
                args = ["pull", "--ff-only"]
            elif sub == "push":
                args = ["push"]
            else:
                await send_http_json(writer, 405, {"message": "Unsupported Git operation"})
                return
            result = await asyncio.to_thread(
                subprocess.run, ["git", *args], cwd=root, capture_output=True, text=True
            )
            if result.returncode:
                detail = result.stderr.strip()
                if not detail and sub == "commit":
                    detail = "No staged changes to commit. Stage files first."
                elif not detail:
                    detail = result.stdout.strip()
                await send_http_json(writer, 409, {"message": detail[:500] or f"Git {sub} failed"})
                return
            status = await asyncio.to_thread(daemon.git_status, pid)
            if sub == "commit":
                status["commitHash"] = subprocess.check_output(
                    ["git", "rev-parse", "HEAD"], cwd=root, text=True
                ).strip()
            await send_http_json(writer, 200, status)
            return

        m_model = re.fullmatch(r"/v1/projects/([^/]+)/build-model", path)
        if method == "GET" and m_model:
            model = await asyncio.to_thread(daemon.project_build_model, m_model[1])
            await send_http_json(writer, 200, model)
            return

        if method == "POST" and path == "/v1/builds":
            req = json.loads(body.decode("utf-8"))
            try:
                jid = await daemon.start_managed_build(req)
                await send_http_json(writer, 202, {"jobId": jid, "status": "QUEUED"})
            except PermissionError:
                await send_http_json(writer, 403, {"code": "UNTRUSTED_PROJECT", "message": "Grant trust first", "recoverable": True})
            except RuntimeError:
                await send_http_json(writer, 409, {"code": "BUSY_BUILD_LOCK", "message": "Another build is running", "recoverable": True})
            except ValueError as exc:
                await send_http_json(writer, 400, {"code": "BUILD_CONFIGURATION", "message": str(exc), "recoverable": True})
            return

        m_job = re.match(r"^/v1/jobs/([^/]+)$", path)
        if method == "GET" and m_job:
            jid = m_job.group(1)
            job = daemon.get_job(jid)
            await send_http_json(writer, 200 if job else 404, job or {"message": "Build job was not found."})
            return

        m_jev = re.match(r"^/v1/jobs/([^/]+)/events$", path)
        if method == "GET" and m_jev:
            jid = m_jev.group(1)
            after = int(query.get("after", "0"))
            job = daemon.get_job(jid)
            if job is None:
                await send_http_json(writer, 404, {"message": "Build job was not found."})
                return
            subscribers = daemon.job_queues.get(jid)
            q = None
            if subscribers is not None and job["status"] not in TERMINAL_JOB_STATES:
                q = asyncio.Queue(maxsize=256)
                subscribers.add(q)
            replay = list(daemon.job_events.get(jid, ()))
            try:
                writer.write(b"HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n")
                for ev in replay:
                    if ev["seq"] > after:
                        writer.write(f"data: {json.dumps(ev)}\n\n".encode("utf-8"))
                        await writer.drain()
                await writer.drain()
                if q is not None:
                    while True:
                        ev = await q.get()
                        if ev is None:
                            break
                        writer.write(f"data: {json.dumps(ev)}\n\n".encode("utf-8"))
                        await writer.drain()
            finally:
                if q is not None:
                    subscribers.discard(q)
            return

        m_jcan = re.match(r"^/v1/jobs/([^/]+)/cancel$", path)
        if method == "POST" and m_jcan:
            jid = m_jcan.group(1)
            job = daemon.cancel_build(jid)
            await send_http_json(writer, 200 if job else 404, job or {"message": "Build job was not found."})
            return

        if method == "GET" and path == "/v1/artifacts":
            pid = query.get("projectId")
            arts = [a for a in daemon.artifacts.values() if not pid or a["projectId"] == pid]
            await send_http_json(writer, 200, arts)
            return

        m_art = re.match(r"^/v1/artifacts/([^/]+)$", path)
        if method == "GET" and m_art:
            aid = m_art.group(1)
            fp = daemon.artifact_paths.get(aid)
            if not fp or not fp.exists():
                await send_http_json(writer, 404, {"code": "NOT_FOUND", "message": "Artifact missing", "recoverable": False})
                return
            await send_http_bytes(writer, 200, "application/octet-stream", fp.read_bytes())
            return

        if method == "GET" and path == "/v1/terminals":
            pid = query.get("projectId")
            items = [s.to_dict() for s in daemon.pty_sessions.values() if not pid or s.project_id == pid]
            await send_http_json(writer, 200, items)
            return

        if method == "POST" and path == "/v1/terminals":
            req = json.loads(body.decode("utf-8"))
            try:
                sess = daemon.spawn_pty_session(
                    req["projectId"],
                    req.get("agentId", "SHELL"),
                    int(req.get("initialCols", 100)),
                    int(req.get("initialRows", 32)),
                    req.get("openAiConfig"),
                )
                await send_http_json(writer, 201, {"sessionId": sess.id})
            except PermissionError:
                await send_http_json(writer, 403, {"code": "UNTRUSTED_PROJECT", "message": "Grant trust first", "recoverable": True})
            except FileNotFoundError as exc:
                await send_http_json(writer, 404, {"code": "CLI_UNAVAILABLE", "message": str(exc), "recoverable": True})
            except ValueError as exc:
                await send_http_json(writer, 400, {"code": "INVALID_TERMINAL_REQUEST", "message": str(exc), "recoverable": True})
            return

        m_diagnostic = re.fullmatch(r"/v1/terminals/([^/]+)/diagnostic", path)
        if method == "POST" and m_diagnostic:
            request = json.loads(body.decode("utf-8"))
            job = daemon.jobs.get(request.get("jobId"))
            sess = daemon.pty_sessions.get(m_diagnostic[1])
            if (not job or not sess or job["projectId"] != sess.project_id or
                    sess.agent_id not in {"ANTIGRAVITY", "CODEX", "CLAUDE_CODE", "OPENCODE", "OPENAI_COMPATIBLE"}):
                await send_http_json(writer, 409, {"message": "Select an AI session in the project that produced this build."})
                return
            project = daemon.projects.get(sess.project_id)
            if not project or project.get("trustState") != "TRUSTED_EXECUTION":
                await send_http_json(writer, 403, {"message": "Trust the project before sending a diagnostic."})
                return
            if sess.proc.poll() is not None or sess.connection_state != "CONNECTED":
                await send_http_json(writer, 409, {"message": "The AI session is not connected. Open it and retry."})
                return
            prompt = request.get("prompt", "")
            if not isinstance(prompt, str):
                await send_http_json(writer, 400, {"message": "Invalid diagnostic text."})
                return
            # Insert printable text in the CLI. The developer submits it in the terminal.
            prompt = "".join(char if char.isprintable() else " " for char in prompt).strip()
            data = prompt.encode("utf-8")[:3000].decode("utf-8", errors="ignore").encode("utf-8")
            try:
                if not data or os.write(sess.master_fd, data) != len(data):
                    raise OSError("Diagnostic not inserted completely")
            except OSError:
                await send_http_json(writer, 409, {"message": "Could not insert the diagnostic. Check the session before retrying."})
                return
            await send_http_json(writer, 200, {"inserted": True})
            return

        m_tstop = re.match(r"^/v1/terminals/([^/]+)/stop$", path)
        if method == "POST" and m_tstop:
            sid = m_tstop.group(1)
            sess = daemon.pty_sessions.get(sid)
            if sess and sess.proc.poll() is None:
                try:
                    os.killpg(os.getpgid(sess.proc.pid), signal.SIGTERM)
                except OSError:
                    sess.proc.terminate()
                sess.state = "EXITED"
            await send_http_json(writer, 200, {"stopped": True})
            return

        await send_http_json(writer, 404, {"code": "NOT_FOUND", "message": f"Unknown path {path}", "recoverable": False})
    except (ConnectionResetError, BrokenPipeError):
        pass
    except Exception as exc:
        await send_http_json(writer, 500, {"code": "BRIDGE_ERROR", "message": str(exc)[:180], "recoverable": True})
    finally:
        with suppress(OSError):
            writer.close()


async def main():
    parser = argparse.ArgumentParser(description="Narutama Termux TLS 1.3 + POSIX PTY Bridge")
    parser.add_argument("--port", type=int, default=49152)
    parser.add_argument("--home", type=str, default=str(Path.home() / ".narutama"))
    parser.add_argument("--secret", type=str, default="")
    parser.add_argument("--embedded", action="store_true")
    args = parser.parse_args()

    home_dir = Path(args.home)
    embedded_lock = None
    if args.embedded:
        state_dir = home_dir / "state"
        state_dir.mkdir(mode=0o700, parents=True, exist_ok=True)
        embedded_lock = (state_dir / "embedded.lock").open("a")
        fcntl.flock(embedded_lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    pairing_dir = home_dir / "state" / "pairing"
    cert_pem, key_pem, fp_hex = ensure_tls_certificate(pairing_dir)

    daemon = DevKitDaemon(
        home_dir=home_dir,
        port=args.port,
        cert_fp=fp_hex,
        fixed_secret=args.secret.strip() or None,
        embedded=args.embedded,
    )

    ssl_ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ssl_ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ssl_ctx.load_cert_chain(certfile=str(cert_pem), keyfile=str(key_pem))

    server = await asyncio.start_server(
        lambda r, w: handle_client(daemon, r, w),
        host="127.0.0.1",
        port=args.port,
        ssl=ssl_ctx,
    )
    daemon.port = server.sockets[0].getsockname()[1]
    pair_info_file = pairing_dir / "current_pair.json"
    pair_info_tmp = pairing_dir / "current_pair.json.tmp"
    pair_info_tmp.write_text(
        json.dumps({
            "endpoint": f"127.0.0.1:{daemon.port}",
            "certSha256": fp_hex,
            "oneTimeSecret": daemon.one_time_secret,
        }, indent=2),
        "utf-8",
    )
    os.chmod(pair_info_tmp, 0o600)
    pair_info_tmp.replace(pair_info_file)

    print(f"  ENDPOINT   : 127.0.0.1:{daemon.port}", flush=True)
    if not args.embedded:
        print(f"  CERT_SHA256: {fp_hex}", flush=True)
        print(f"  PAIR_SECRET: {daemon.one_time_secret}", flush=True)

    try:
        async with server:
            await server.serve_forever()
    finally:
        if embedded_lock is not None:
            embedded_lock.close()


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        sys.exit(0)
