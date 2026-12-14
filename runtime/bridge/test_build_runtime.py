import asyncio
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import AsyncMock, patch

from devkitd import DevKitDaemon, atomic_json, missing_local_modules, model_fingerprint


class EmbeddedProjectStartupTest(unittest.TestCase):
    def test_first_launch_waits_for_a_user_project_and_preserves_it_on_restart(self):
        home = Path(self.enterContext(tempfile.TemporaryDirectory()))
        daemon = DevKitDaemon(home, 0, "test-cert", embedded=True)
        self.addCleanup(daemon.artifact_cache.cleanup)
        self.assertEqual(daemon.projects, {})

        project = daemon._create_template_project(
            "My App", "id.example.myapp", "java-xml-agp87", daemon.embedded_profile
        )
        self.assertTrue((home / project["relativeRootId"] / "app" / "build.gradle.kts").is_file())
        restarted = DevKitDaemon(home, 0, "test-cert", embedded=True)
        self.addCleanup(restarted.artifact_cache.cleanup)
        self.assertEqual(list(restarted.projects), [project["id"]])


class BuildRuntimeTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        home = self.enterContext(tempfile.TemporaryDirectory())
        self.daemon = DevKitDaemon(Path(home), 0, "test-cert")
        self.addCleanup(self.daemon.artifact_cache.cleanup)
        self.project_id = next(iter(self.daemon.projects))
        self.root = self.daemon._resolve_safe_path(self.project_id, "")
        self.daemon.projects[self.project_id]["trustState"] = "TRUSTED_EXECUTION"

    async def test_run_uses_synced_module_variant_and_custom_build_directory(self):
        settings = self.root / "settings.gradle.kts"
        settings.write_text('include(":mobile")\nproject(":mobile").projectDir = file("client")\n')
        model = {
            "inputs": [],
            "fingerprint": model_fingerprint(self.root, []),
            "modules": [{
                "path": ":mobile",
                "buildDirectory": "out/mobile",
                "variants": [{"name": "demoDebug", "debuggable": True}, {"name": "fullDebug", "debuggable": True}],
            }],
        }
        atomic_json(self.daemon.state_dir / "build-models" / f"{self.project_id}.json", model)
        build_dir = self.root / "out/mobile"
        for variant in ("demoDebug", "fullDebug"):
            output = build_dir / "outputs/apk" / variant
            output.mkdir(parents=True)
            (output / f"{variant}.apk").touch()
            (output / "output-metadata.json").write_text(json.dumps({
                "variantName": variant, "elements": [{"outputFile": f"{variant}.apk"}],
            }))
        request = {"projectId": self.project_id, "module": ":mobile", "variant": "demoDebug"}
        with patch.object(self.daemon, "_run_build_task", new_callable=AsyncMock):
            job_id = await self.daemon.start_managed_build(request)
            await asyncio.sleep(0)
        self.assertIn(":mobile:assembleDemoDebug", self.daemon.jobs[job_id]["commandArgv"])
        outputs = list(self.daemon._artifact_outputs(self.root, ":mobile", "assembleDebug", build_dir, "demoDebug"))
        self.assertEqual(outputs, [(build_dir / "outputs/apk/demoDebug/demoDebug.apk", "demoDebug")])

        self.daemon.active_build_job_id = None
        settings.write_text('include(":other")\n')
        (self.root / "other").mkdir()
        with self.assertRaisesRegex(ValueError, "Sync Gradle"):
            await self.daemon.start_managed_build(request)

    async def test_diagnoses_missing_module_before_starting_gradle(self):
        (self.root / "settings.gradle.kts").unlink(missing_ok=True)
        (self.root / "settings.gradle").write_text("include ':missing-sdk-2.0.8'\ninclude ':app'\n")
        self.assertEqual(missing_local_modules(self.root), [":missing-sdk-2.0.8"])
        self.assertIn(":missing-sdk-2.0.8", self.daemon.project_build_model(self.project_id)["issues"][0])
        with self.assertRaisesRegex(ValueError, r":missing-sdk-2\.0\.8"):
            await self.daemon.start_managed_build({"projectId": self.project_id, "task": "SYNC_PROJECT"})
        self.assertIsNone(self.daemon.active_build_job_id)

    async def test_restart_recovers_job_and_allows_the_next_build(self):
        request = {"projectId": self.project_id, "task": "ASSEMBLE_DEBUG"}
        with patch.object(self.daemon, "_run_build_task", new_callable=AsyncMock):
            job_id = await self.daemon.start_managed_build(request)
            self.assertEqual(self.daemon.cancel_build(job_id)["status"], "CANCELLING")
            await asyncio.sleep(0)
        restarted = DevKitDaemon(self.daemon.home_dir, 0, "test-cert")
        self.addCleanup(restarted.artifact_cache.cleanup)
        restarted.projects[self.project_id]["trustState"] = "TRUSTED_EXECUTION"
        self.assertEqual(restarted.get_job(job_id)["status"], "INTERRUPTED")
        self.assertEqual(restarted.cancel_build(job_id)["status"], "INTERRUPTED")
        with patch.object(restarted, "_run_build_task", new_callable=AsyncMock):
            self.assertNotEqual(await restarted.start_managed_build(request), job_id)
            await asyncio.sleep(0)

    async def test_cancel_keeps_build_slot_until_process_group_stops(self):
        request = {"projectId": self.project_id, "task": "ASSEMBLE_DEBUG"}
        running = asyncio.Event()
        stopping = asyncio.Event()
        release = asyncio.Event()

        class Process:
            pid = 9810
            returncode = None
            stdout = asyncio.StreamReader()
            stderr = asyncio.StreamReader()

            async def wait(self):
                await release.wait()
                return self.returncode

        proc = Process()

        async def spawn(*args, **kwargs):
            running.set()
            return proc

        async def stop(_pid):
            stopping.set()
            await release.wait()
            proc.returncode = -15
            proc.stdout.feed_eof()
            proc.stderr.feed_eof()

        with (
            patch.object(self.daemon, "_gradle_prefix", return_value=[sys.executable]),
            patch("devkitd.asyncio.create_subprocess_exec", side_effect=spawn),
            patch("devkitd.stop_build_group", side_effect=stop),
        ):
            async with asyncio.timeout(5):
                job = await self.daemon.start_managed_build(request)
                await running.wait()
                self.assertEqual(self.daemon.cancel_build(job)["status"], "CANCELLING")
                await stopping.wait()
                with self.assertRaisesRegex(RuntimeError, "BUSY_BUILD_LOCK"):
                    await self.daemon.start_managed_build(request)
                release.set()
                while self.daemon.active_build_job_id is not None:
                    await asyncio.sleep(0)
                self.assertEqual(self.daemon.get_job(job)["status"], "CANCELLED")
