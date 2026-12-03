"""Offline tests for the Termux updater (android/termux/update.sh).

Run: python3 tests/termux/test_update.py
Each test builds a throwaway origin repository and device checkout in a temporary folder and runs update.sh
with a temporary HOME and PREFIX, so nothing outside that folder is read or written and no network is used.
"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

UPDATE_SH = Path(__file__).resolve().parents[2] / "android" / "termux" / "update.sh"
BASH = shutil.which("bash")
GIT = shutil.which("git")


@unittest.skipUnless(BASH and GIT, "needs bash and git on PATH")
class TermuxUpdateTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = Path(self.tmp.name)
        self.home = root / "home"
        self.prefix = root / "prefix"
        self.work = root / "work"
        self.origin = root / "origin.git"
        self.repo = self.home / "pixel"
        for d in (self.home / "bin", self.prefix / "bin", root / "tmp"):
            d.mkdir(parents=True)
        # update.sh calls python3; point it at this interpreter (Windows only has `python`).
        shim = self.home / "bin" / "python3"
        shim.write_text('#!/bin/sh\nexec "%s" "$@"\n' % Path(sys.executable).as_posix(), encoding="utf-8")
        shim.chmod(0o755)
        self.env = dict(
            os.environ,
            HOME=str(self.home),
            PREFIX=str(self.prefix),
            TMPDIR=str(root / "tmp"),
            PIXEL_REPO_DIR=str(self.repo),
            PIXEL_UPDATE_BRANCH="main",
            PIXEL_MESH_ENV=str(root / "missing-config.env"),
            PIXEL_UPDATE_ALLOWED_SIGNERS=str(root / "missing-allowed-signers"),
            GIT_CONFIG_NOSYSTEM="1",
            GIT_CONFIG_GLOBAL=str(root / "gitconfig"),
            GIT_AUTHOR_NAME="test", GIT_AUTHOR_EMAIL="test@example.invalid",
            GIT_COMMITTER_NAME="test", GIT_COMMITTER_EMAIL="test@example.invalid",
        )
        self.env.pop("PIXEL_UPDATE_REQUIRE_SIGNED", None)
        self.git("init", "-q", "-b", "main", str(self.work))
        self.commit_mesh("v1")
        self.git("clone", "-q", "--bare", str(self.work), str(self.origin))
        self.git("-C", str(self.work), "remote", "add", "origin", self.origin.as_posix())
        self.git("clone", "-q", self.origin.as_posix(), str(self.repo))

    def tearDown(self):
        self.tmp.cleanup()

    def git(self, *args):
        return subprocess.run([GIT, *args], env=self.env, check=True, capture_output=True, text=True).stdout.strip()

    def commit_mesh(self, version, manifest="bin/mesh\n"):
        base = self.work / "android" / "termux"
        (base / "bin").mkdir(parents=True, exist_ok=True)
        (base / "install-manifest.txt").write_text(manifest, encoding="utf-8", newline="\n")
        (base / "bin" / "mesh").write_text("#!/bin/bash\necho %s\n" % version, encoding="utf-8", newline="\n")
        self.git("-C", str(self.work), "add", "-A")
        self.git("-C", str(self.work), "commit", "-q", "-m", version)

    def run_update(self, *args):
        p = subprocess.run([BASH, str(UPDATE_SH), *args], env=self.env, capture_output=True, text=True, timeout=120)
        return p.returncode, p.stdout + p.stderr

    def state(self):
        path = self.home / ".local" / "state" / "pixel-updater" / "state.json"
        return json.loads(path.read_text(encoding="utf-8"))

    def installed_mesh(self):
        path = self.prefix / "bin" / "mesh"
        return path.read_text(encoding="utf-8") if path.exists() else ""

    def head(self):
        return self.git("-C", str(self.repo), "rev-parse", "HEAD")

    def test_first_run_without_state_installs_the_scripts(self):
        # No state file: nothing is known to be installed, so HEAD must not be recorded as deployed unsynced.
        code, out = self.run_update()
        self.assertEqual(code, 0, out)
        self.assertIn("echo v1", self.installed_mesh())
        self.assertEqual(self.state()["status"], "updated")
        self.assertEqual(self.state()["deployed_sha"], self.head())
        code, out = self.run_update()
        self.assertEqual(code, 0, out)
        self.assertIn("up to date", out)

    def test_sync_interrupted_after_the_pull_is_retried(self):
        code, out = self.run_update()
        self.assertEqual(code, 0, out)
        v1 = self.head()
        self.commit_mesh("v2")
        self.git("-C", str(self.work), "push", "-q", "origin", "main")
        # A run killed between `git merge` and the install loop leaves HEAD on v2 and the state on v1.
        self.git("-C", str(self.repo), "pull", "-q", "--ff-only")
        self.assertNotEqual(self.head(), v1)
        self.assertEqual(self.state()["deployed_sha"], v1)
        code, out = self.run_update("--check")
        self.assertIn("UPDATE_AVAILABLE", out)
        code, out = self.run_update()
        self.assertEqual(code, 0, out)
        self.assertIn("echo v2", self.installed_mesh())
        self.assertEqual(self.state()["deployed_sha"], self.head())

    def test_failed_first_sync_is_not_recorded_as_deployed(self):
        self.commit_mesh("v2", manifest="bin/../escape\n")
        self.git("-C", str(self.work), "push", "-q", "origin", "main")
        self.git("-C", str(self.repo), "pull", "-q", "--ff-only")
        code, out = self.run_update()
        self.assertNotEqual(code, 0, out)
        self.assertEqual(self.state()["status"], "failed")
        self.assertEqual(self.state()["deployed_sha"], "")
        self.assertEqual(self.installed_mesh(), "")


if __name__ == "__main__":
    unittest.main()
