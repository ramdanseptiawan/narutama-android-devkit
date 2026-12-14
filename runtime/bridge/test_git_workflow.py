import asyncio
import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import AsyncMock, Mock

from devkitd import DevKitDaemon, handle_client


class GitWorkflowTest(unittest.IsolatedAsyncioTestCase):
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

    async def commit(self):
        body = json.dumps({"message": "Fixture commit"}).encode()
        reader = asyncio.StreamReader()
        headers = (
            f"POST /v1/projects/{self.project_id}/git/commit HTTP/1.1\r\n"
            f"Authorization: Bearer fixture\r\nContent-Length: {len(body)}\r\n\r\n"
        )
        reader.feed_data(headers.encode() + body)
        reader.feed_eof()
        writer = Mock()
        writer.drain = AsyncMock()
        writer.wait_closed = AsyncMock()
        await handle_client(self.daemon, reader, writer)
        reply = b"".join(call.args[0] for call in writer.write.call_args_list)
        headers, body = reply.split(b"\r\n\r\n", 1)
        return int(headers.split()[1]), json.loads(body)

    async def test_commit_preserves_unstaged_files_and_later_edits(self):
        (self.root / "selected file.txt").write_text("staged")
        self.git("add", "selected file.txt")
        (self.root / "selected file.txt").write_text("edited after staging")
        (self.root / "excluded.txt").write_text("untracked")
        status, body = await self.commit()
        self.assertEqual(status, 200)
        self.assertEqual(self.git("show", "HEAD:selected file.txt"), "staged")
        self.assertEqual(self.git("show", "--format=", "--name-only", "HEAD"), "selected file.txt")
        self.assertEqual(body["commitHash"], self.git("rev-parse", "HEAD"))
        self.assertIn("excluded.txt", self.git("status", "--short"))

    async def test_commit_reports_empty_index_as_a_failure(self):
        head = self.git("rev-parse", "HEAD")
        status, body = await self.commit()
        self.assertEqual(status, 409)
        self.assertIn("stage", body["message"].lower())
        self.assertEqual(self.git("rev-parse", "HEAD"), head)
