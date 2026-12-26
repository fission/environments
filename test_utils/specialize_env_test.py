"""Run with python3 test_utils/specialize_env_test.py python|nodejs."""
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import tempfile
import time
import unittest
import urllib.error
import urllib.request

ROOT = Path(__file__).resolve().parents[1]
RUNTIME = sys.argv.pop(1)


class Specialization(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.value = secrets.token_hex(16)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            port = str(sock.getsockname()[1])
        self.url = "http://127.0.0.1:" + port
        env = dict(os.environ, USERFUNCVOL=str(self.root), RUNTIME_PORT=port,
                   WSGI_FRAMEWORK="GEVENT", MOCK_FETCHER="true", LOAD_ESM="false")
        if RUNTIME == "python":
            command = [sys.executable, "server.py"]
            self.path = self.root / "fixture.py"
            self.path.write_text("import os\nvalue = os.getenv('TEST_REVISION', 'legacy')\ndef main(): return value\n")
        elif RUNTIME == "nodejs":
            command = ["node", "server.js", "--port", port]
            self.path = self.root / "fixture.cjs"
            self.path.write_text("const value = process.env.TEST_REVISION || 'legacy'; module.exports = async () => ({status: 200, body: value});")
        else:
            raise ValueError("expected python or nodejs")
        self.info = {"filepath": str(self.path), "functionName": ""}
        self.log = (self.root / "server.log").open("w")
        self.addCleanup(self.log.close)
        self.proc = subprocess.Popen(command, cwd=ROOT / RUNTIME, env=env,
                                     stdout=self.log, stderr=subprocess.STDOUT)
        self.addCleanup(self.stop)
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline and self.proc.poll() is None:
            try:
                with socket.create_connection(("127.0.0.1", int(port)), timeout=1):
                    return
            except OSError:
                time.sleep(0.05)
        self.fail((self.root / "server.log").read_text())

    def stop(self):
        self.proc.terminate()
        self.proc.wait(timeout=5)
        self.log.close()
        self.assertNotIn(self.value, (self.root / "server.log").read_text())

    def call(self, route, payload=None):
        data = None if payload is None else json.dumps(payload).encode()
        req = urllib.request.Request(self.url + route, data=data, headers={"Content-Type": "application/json"})
        try:
            response = urllib.request.urlopen(req, timeout=5)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            return response.status, response.read().decode()

    def test_applied_at_import(self):
        self.info["envVars"] = {"TEST_REVISION": self.value}
        code, body = self.call("/v2/specialize-env", self.info)
        self.assertEqual(code, 200, body)
        self.assertEqual(json.loads(body), {"envApplied": True})
        self.assertFalse((self.root / "state.json").exists())
        self.assertEqual(self.call("/"), (200, self.value))
        for route in ("/v2/specialize-env", "/specialize", "/v2/specialize"):
            self.assertIn(self.call(route, self.info)[0], (400, 409))
        self.assertEqual(self.call("/"), (200, self.value))

    def test_import_error(self):
        self.path.write_text("import os\nraise ValueError(os.environ['TEST_REVISION'])" if RUNTIME == "python"
                             else "throw Error(process.env.TEST_REVISION)")
        self.info["envVars"] = {"TEST_REVISION": self.value}
        code, body = self.call("/v2/specialize-env", self.info)
        self.assertEqual(code, 500)
        self.assertNotIn(self.value, body)
        self.assertIn(self.call("/v2/specialize", self.info)[0], (400, 409))

    def test_legacy(self):
        for invalid in (None, [], {"BAD": 1}, {"BAD=NAME": "x"}):
            self.assertEqual(self.call("/v2/specialize-env", dict(self.info, envVars=invalid))[0], 400)
        self.assertIn(self.call("/v2/specialize", self.info)[0], (200, 202))
        self.assertEqual(self.call("/"), (200, "legacy"))
        self.assertIn(self.call("/v2/specialize", self.info)[0], (400, 409))


if __name__ == "__main__":
    unittest.main()
