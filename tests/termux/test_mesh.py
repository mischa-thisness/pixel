"""Offline tests for the Termux `mesh` CLI (android/termux/bin/mesh).

Run: python3 tests/termux/test_mesh.py
Every test uses a temporary HOME and config, never touches the network and stubs subprocess calls.
"""
import contextlib
import importlib.machinery
import importlib.util
import io
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

MESH = Path(__file__).resolve().parents[2] / "android" / "termux" / "bin" / "mesh"


def load_mesh(env):
    """Imports the mesh script as a module with the given environment (it reads paths at import)."""
    with mock.patch.dict(os.environ, env, clear=False):
        loader = importlib.machinery.SourceFileLoader("mesh_cli", str(MESH))
        spec = importlib.util.spec_from_loader("mesh_cli", loader)
        mod = importlib.util.module_from_spec(spec)
        loader.exec_module(mod)
    return mod


class MeshTestCase(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.home = Path(self.tmp.name)
        self.env_file = self.home / "config.env"
        self.token_file = self.home / "mesh-token"
        self.env = {
            "HOME": str(self.home),
            "PIXEL_MESH_ENV": str(self.env_file),
            "PIXEL_CONFIG_PATH": str(self.home / "missing-config.json"),
            "PIXEL_MESH_TOKEN_FILE": str(self.token_file),
            "PIXEL_REPO_DIR": str(self.home / "pixel"),
        }
        for key in ("PIXEL_PRIMARY_URL", "PIXEL_SECONDARY_URL", "PIXEL_BOOKCAST_URL", "PIXEL_APOLLO_URL"):
            self.env[key] = ""

    def tearDown(self):
        self.tmp.cleanup()

    def run_mesh(self, *argv, extra_env=None):
        """Runs main() and returns (exit code, stdout, stderr)."""
        env = dict(self.env, **(extra_env or {}))
        mod = load_mesh(env)
        out, err = io.StringIO(), io.StringIO()
        code = 0
        with mock.patch.dict(os.environ, env, clear=False), mock.patch.object(sys, "argv", ["mesh", *argv]), \
                contextlib.redirect_stdout(out), contextlib.redirect_stderr(err):
            try:
                mod.main()
            except SystemExit as e:
                if isinstance(e.code, str):
                    err.write(e.code)
                    code = 1
                else:
                    code = e.code or 0
        return code, out.getvalue(), err.getvalue()


class HelpWithoutToken(MeshTestCase):
    def test_help_works_without_token(self):
        for arg in ("help", "--help", "-h"):
            code, out, _ = self.run_mesh(arg)
            self.assertEqual(code, 0, arg)
            self.assertIn("mesh doctor", out)
            self.assertIn("peer server", out)

    def test_unknown_command_prints_usage_and_fails(self):
        code, _, err = self.run_mesh("bogus")
        self.assertEqual(code, 2)
        self.assertIn("Usage:", err)

    def test_doctor_reports_missing_token_without_reading_it(self):
        code, out, _ = self.run_mesh("doctor")
        self.assertEqual(code, 0)
        self.assertIn("mesh token", out)
        self.assertIn("missing", out)

    def test_doctor_never_prints_token(self):
        self.token_file.write_text("placeholder-token-value\n", encoding="utf-8")
        code, out, _ = self.run_mesh("doctor")
        self.assertEqual(code, 0)
        self.assertNotIn("placeholder-token-value", out)

    def test_peer_commands_explain_missing_token(self):
        code, _, err = self.run_mesh("exec", "primary", "true")
        self.assertEqual(code, 1)
        self.assertIn("mesh doctor", err)

    def test_apollo_needs_no_token(self):
        with mock.patch("subprocess.run") as run:
            run.return_value.returncode = 0
            code, _, _ = self.run_mesh("apollo", extra_env={"PIXEL_APOLLO_URL": "https://100.64.0.11:47990"})
        self.assertEqual(code, 0)
        run.assert_called_once()

    def test_update_phone_needs_no_token(self):
        code, out, _ = self.run_mesh("update", "phone")
        self.assertEqual(code, 0)
        self.assertIn("run install-autoupdate.sh first", out)

    def test_update_all_without_token_skips_peers(self):
        code, out, _ = self.run_mesh("update", "all", extra_env={"PIXEL_PRIMARY_URL": "https://primary.example.invalid"})
        self.assertEqual(code, 0)
        self.assertIn("Skipped: no mesh token", out)


if __name__ == "__main__":
    unittest.main(verbosity=2)
