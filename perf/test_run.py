"""Regression checks for T21 test endpoints and interrupted load stages."""
from pathlib import Path
import os
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import Mock, call, patch

import run
import fixture


class EndpointTest(unittest.TestCase):
    def test_remote_stage_routes_preparation_sampling_load_and_audit(self):
        with tempfile.TemporaryDirectory() as directory:
            key = Path(directory) / "fixture.key"
            key.touch()
            args = ["run.py", "withdrawal", "--run", "82", "--out", directory, "--key-file", str(key),
                    "--base-url", "https://gateway.test:9443", "--redis-host", "cache.test",
                    "--redis-port", "16380", "--redis-db", "3", "--mysql-host", "database.test",
                    "--mysql-port", "19307"]
            with (patch.dict(os.environ, {"T21_REDIS_PASSWORD": "synthetic-only"}), patch.object(sys, "argv", args),
                  patch.object(run.subprocess, "run") as phase,
                  patch.object(run.subprocess, "Popen") as load, patch.object(run.redis, "Redis") as sample,
                  patch.object(run, "summarize", return_value={})):
                phase.return_value = subprocess.CompletedProcess([], 0, stdout="")
                load.return_value.poll.return_value = 0
                load.return_value.returncode = 0
                self.assertEqual(run.main(), 0)
            self.assertEqual([c.args[0][3] for c in phase.call_args_list], ["seed", "audit"])
            for c in phase.call_args_list:
                command = c.args[0]
                for flag, value in [("--redis-host", "cache.test"), ("--redis-port", "16380"),
                                    ("--redis-db", "3"), ("--mysql-host", "database.test"),
                                    ("--mysql-port", "19307")]:
                    self.assertEqual(command[command.index(flag) + 1], value)
            self.assertEqual(sample.call_args.kwargs["host"], "cache.test")
            self.assertEqual(sample.call_args.kwargs["port"], 16380)
            self.assertEqual(sample.call_args.kwargs["db"], 3)
            self.assertEqual(sample.call_args.kwargs["password"], "synthetic-only")
            self.assertIn("BASE_URL=https://gateway.test:9443", load.call_args.args[0])

    def test_fixture_connects_to_the_configured_databases(self):
        args = ["fixture.py", "audit", "registration", "--run", "82", "--redis-host", "cache.test",
                "--redis-port", "16380", "--mysql-host", "database.test", "--mysql-port", "19307"]
        with (patch.dict(os.environ, {"T21_REDIS_PASSWORD": "synthetic-only"}), patch.object(sys, "argv", args),
              patch.object(fixture.redis, "Redis") as cache,
              patch.object(fixture.pymysql, "connect") as sql,
              patch.object(fixture.Fixture, "audit", return_value={"passed": True})):
            self.assertEqual(fixture.main(), 0)
        self.assertEqual((cache.call_args.kwargs["host"], cache.call_args.kwargs["port"]), ("cache.test", 16380))
        self.assertEqual(cache.call_args.kwargs["password"], "synthetic-only")
        self.assertEqual((sql.call_args.kwargs["host"], sql.call_args.kwargs["port"]), ("database.test", 19307))


class SeedBatchTest(unittest.TestCase):
    def test_permission_and_active_enrollment_each_use_one_mysql_statement_per_chunk(self):
        # Exercise PyMySQL's actual executemany expansion without a server.
        db = fixture.pymysql.connect(defer_connect=True)
        db.server_status = 0
        cursor = db.cursor()
        cursor.execute = Mock(return_value=1)
        cursor.fetchone = Mock(return_value=(0,))
        db.cursor = Mock(return_value=cursor)
        db.commit = Mock()
        args = ["fixture.py", "seed", "withdrawal", "--run", "82", "--students", "20",
                "--classes", "40", "--cases", "20"]
        with (patch.object(sys, "argv", args), patch.object(fixture.redis, "Redis") as cache,
              patch.object(fixture.pymysql, "connect", return_value=db)):
            cache.return_value.get.return_value = None
            cache.return_value.scard.return_value = 0
            self.assertEqual(fixture.main(), 0)
        statements = [bytes(c.args[0]).decode() if isinstance(c.args[0], (bytes, bytearray))
                      else c.args[0] for c in cursor.execute.call_args_list]
        for table in ("rt_permission", "rt_enrollment"):
            with self.subTest(table=table):
                inserts = [q for q in statements if q.startswith("INSERT INTO " + table)]
                self.assertEqual(len(inserts), 1)
                self.assertEqual(inserts[0].count("t21-82-s-"), 20)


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
