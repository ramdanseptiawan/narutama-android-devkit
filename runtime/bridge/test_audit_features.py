import asyncio
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import AsyncMock, Mock

from devkitd import DevKitDaemon, handle_client


class AuditFeaturesBridgeTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        home = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.daemon = DevKitDaemon(home, 0, "fixture")
        self.addCleanup(self.daemon.artifact_cache.cleanup)
        self.project_id = next(iter(self.daemon.projects))
        self.root = self.daemon.projects_dir / self.project_id
        self.daemon.active_tokens["fixture"] = "fixture"
        self.git("config", "user.name", "Narutama Test")
        self.git("config", "user.email", "test@example.invalid")
        self.git("add", "-A")
        self.git("commit", "--allow-empty", "-m", "Baseline")

    def git(self, *args):
        return subprocess.check_output(["git", "-C", str(self.root), *args], text=True).strip()

    async def request(self, method: str, path: str, payload=None):
        body = json.dumps(payload).encode() if payload is not None else b""
        reader = asyncio.StreamReader()
        headers = (
            f"{method} {path} HTTP/1.1\r\n"
            f"Authorization: Bearer fixture\r\n"
            f"Content-Length: {len(body)}\r\n\r\n"
        )
        reader.feed_data(headers.encode() + body)
        reader.feed_eof()
        writer = Mock()
        writer.drain = AsyncMock()
        writer.wait_closed = AsyncMock()
        await handle_client(self.daemon, reader, writer)
        reply = b"".join(call.args[0] for call in writer.write.call_args_list)
        resp_headers, resp_body = reply.split(b"\r\n\r\n", 1)
        return int(resp_headers.split()[1]), json.loads(resp_body)

    async def test_rename_project(self):
        status, body = await self.request("PATCH", f"/v1/projects/{self.project_id}", {"displayName": "Renamed App"})
        self.assertEqual(status, 200)
        self.assertEqual(body["displayName"], "Renamed App")

    async def test_search_in_files(self):
        (self.root / "HelloSearch.kt").write_text("fun greetUser() {\n    println(\"NarutamaRocks\")\n}\n")
        status, body = await self.request("GET", f"/v1/projects/{self.project_id}/search?q=narutamarocks&caseSensitive=false")
        self.assertEqual(status, 200)
        self.assertTrue(any(m["relativePath"] == "HelloSearch.kt" and m["line"] == 2 for m in body))

        status2, body2 = await self.request("GET", f"/v1/projects/{self.project_id}/search?q=narutamarocks&caseSensitive=true")
        self.assertEqual(status2, 200)
        self.assertFalse(any(m["relativePath"] == "HelloSearch.kt" for m in body2))

    async def test_git_per_file_stage_unstage_discard_branch_and_log(self):
        (self.root / "a.txt").write_text("alpha")
        (self.root / "b.txt").write_text("beta")
        status, body = await self.request("POST", f"/v1/projects/{self.project_id}/git/stage", {"path": "a.txt"})
        self.assertEqual(status, 200)
        staged_paths = {c["relativePath"] for c in body["changes"] if c["staged"]}
        self.assertIn("a.txt", staged_paths)
        self.assertNotIn("b.txt", staged_paths)

        status, body = await self.request("POST", f"/v1/projects/{self.project_id}/git/unstage", {"path": "a.txt"})
        self.assertEqual(status, 200)
        self.assertFalse(any(c["relativePath"] == "a.txt" and c["staged"] for c in body["changes"]))

        status, _ = await self.request("POST", f"/v1/projects/{self.project_id}/git/discard", {"path": "b.txt"})
        self.assertEqual(status, 200)
        self.assertFalse((self.root / "b.txt").exists())

        status, _ = await self.request("POST", f"/v1/projects/{self.project_id}/git/checkout", {"branch": "feat/audit", "create": True})
        self.assertEqual(status, 200)

        status, branches = await self.request("GET", f"/v1/projects/{self.project_id}/git/branches")
        self.assertEqual(status, 200)
        self.assertEqual(branches["current"], "feat/audit")
        self.assertIn("feat/audit", branches["branches"])

        status, commits = await self.request("GET", f"/v1/projects/{self.project_id}/git/log?limit=5")
        self.assertEqual(status, 200)
        self.assertGreaterEqual(len(commits), 1)
        self.assertEqual(commits[0]["subject"], "Baseline")

    async def test_custom_gradle_task_rejects_flag_injection(self):
        with self.assertRaises(ValueError):
            await self.daemon.start_managed_build({
                "projectId": self.project_id,
                "task": "CUSTOM",
                "customTask": "--info",
            })
