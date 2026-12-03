"""Regression checks for stopping an interrupted k6 stage."""
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, call, patch

import run


class StageCleanupTest(unittest.TestCase):
    def interrupt_stage(self, process, error):
        with tempfile.TemporaryDirectory() as directory:
            key = Path(directory) / "synthetic.key"
            key.touch()
            args = ["run.py", "registration", "--run", "1", "--out", directory, "--key-file", str(key)]
            with (patch.object(sys, "argv", args), patch.object(run.subprocess, "run") as phase,
                  patch.object(run.subprocess, "Popen", return_value=process), patch.object(run.redis, "Redis"),
                  patch.object(run.time, "sleep"), patch.object(run.psutil, "virtual_memory", side_effect=error)):
                phase.return_value = subprocess.CompletedProcess([], 0, stdout="")
                with self.assertRaises(type(error)) as failure:
                    run.main()
                self.assertIs(failure.exception, error)
                self.assertEqual(phase.call_count, 1)  # Only the seed phase ran.

    def test_sampling_failure_terminates_and_reaps_child(self):
        process = Mock()
        process.poll.return_value = None
        self.interrupt_stage(process, OSError("resource sampling failed"))
        self.assertEqual(process.method_calls, [call.poll(), call.terminate(), call.wait(timeout=5)])

    def test_keyboard_interrupt_kills_unresponsive_child_and_waits(self):
        process = Mock()
        process.poll.return_value = None
        process.wait.side_effect = [subprocess.TimeoutExpired("k6", 5), 1]
        self.interrupt_stage(process, KeyboardInterrupt())
        self.assertEqual(process.method_calls, [
            call.poll(), call.terminate(), call.wait(timeout=5), call.kill(), call.wait()
        ])

    def test_cleanup_error_preserves_sampling_failure(self):
        process = Mock()
        process.poll.return_value = None
        process.wait.side_effect = subprocess.TimeoutExpired("k6", 5)
        process.kill.side_effect = OSError("kill failed")
        error = OSError("resource sampling failed")
        self.interrupt_stage(process, error)
        self.assertIn("kill failed", error.__notes__[0])

    def test_sampling_failure_stops_live_child(self):
        with subprocess.Popen([sys.executable, "-c", "import time; time.sleep(30)"]) as child:
            try:
                self.interrupt_stage(child, OSError("resource sampling failed"))
                self.assertIsNotNone(child.returncode)
            finally:
                child.kill()
