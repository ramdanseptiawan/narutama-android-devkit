import asyncio
import json
import os
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock

from devkitd import DevKitDaemon, handle_client


class TerminalDiagnosticTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        home = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.daemon = DevKitDaemon(home, 0, "fixture")
        self.addCleanup(self.daemon.artifact_cache.cleanup)
        self.project_id = next(iter(self.daemon.projects))
        self.daemon.active_tokens["fixture"] = "fixture"
        self.daemon.jobs["fixture-job"] = {"projectId": self.project_id}

        self.read_fd, self.write_fd = os.pipe()
        self.addCleanup(os.close, self.read_fd)
        self.addCleanup(os.close, self.write_fd)
        os.set_blocking(self.read_fd, False)
        self.session = SimpleNamespace(
            project_id=self.project_id, agent_id="CODEX", connection_state="CONNECTED",
            proc=Mock(poll=Mock(return_value=None)), master_fd=self.write_fd,
        )
        self.daemon.pty_sessions["fixture-terminal"] = self.session

    async def insert_diagnostic(self):
        body = json.dumps({"jobId": "fixture-job", "prompt": "First error\nSecond error"}).encode()
        reader = asyncio.StreamReader()
        headers = (
            "POST /v1/terminals/fixture-terminal/diagnostic HTTP/1.1\r\n"
            f"Authorization: Bearer fixture\r\nContent-Length: {len(body)}\r\n\r\n"
        )
        reader.feed_data(headers.encode() + body)
        reader.feed_eof()
        writer = Mock()
        writer.drain = AsyncMock()
        writer.wait_closed = AsyncMock()
        await handle_client(self.daemon, reader, writer)
        reply = b"".join(call.args[0] for call in writer.write.call_args_list)
        return int(reply.split()[1])

    async def test_only_literal_text_is_inserted_into_the_connected_cli(self):
        self.assertEqual(await self.insert_diagnostic(), 200)
        self.assertEqual(os.read(self.read_fd, 4096), b"First error Second error")

    async def test_shell_disconnected_or_different_project_sessions_receive_nothing(self):
        for field, value in (("agent_id", "SHELL"), ("connection_state", "DISCONNECTED"), ("project_id", "other")):
            with self.subTest(field=field):
                current = getattr(self.session, field)
                setattr(self.session, field, value)
                self.assertEqual(await self.insert_diagnostic(), 409)
                with self.assertRaises(BlockingIOError):
                    os.read(self.read_fd, 4096)
                setattr(self.session, field, current)
