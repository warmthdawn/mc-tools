import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/"src"))
import mcenv
from common import Problem
from env import supervisor


class Processes(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        base = Path(tmp.name).resolve()
        self.game = base/"run"
        self.game.mkdir()
        cache = patch.dict(os.environ, MCTOOLS_CACHE=str(base/"cache"))
        cache.start()
        self.addCleanup(cache.stop)

    def cli(self, *args):
        with patch.object(sys, "argv", ["mcenv", *map(str,args)]):
            return mcenv.run(mcenv.parse())

    def test_isolation(self):
        origin = self.game.parent/"base"/"versions"/"original"
        (origin/"mods").mkdir(parents=True)
        (origin/"original.json").write_text('{"gameVersion":"1.20.1"}')
        (origin/"mods/example.jar").write_bytes(b"source")
        (origin/"saves").mkdir()
        self.cli("client","init","-C",self.game,"--from",origin,"--copy","mods")
        self.assertFalse((self.game/"saves").exists())
        (self.game/"mods/example.jar").write_bytes(b"dest")
        self.assertEqual((origin/"mods/example.jar").read_bytes(), b"source")
        with self.assertRaisesRegex(Problem, "empty_directory_required"):
            self.cli("client","init","-C",self.game,"--from",origin)

    def test_supervisor(self):
        program = """import sys
print('Done (1.2s)! For help, type "help"',flush=True)
for line in sys.stdin:
    print(line.strip(),flush=True)
    if line.strip() == 'stop': break"""
        state = supervisor.spawn(self.game,[sys.executable,"-u","-c",program],{})
        args = ["-C",self.game,"--run-id",state["runId"]]
        try:
            self.cli("server","wait",*args,"--timeout","5")
            self.assertEqual(len(self.cli("list")["runs"]),1)
            with self.assertRaisesRegex(Problem, "wrong_run_id"):
                self.cli("server","stop","-C",self.game,"--run-id","unrelated")
            with self.assertRaisesRegex(Problem, "wrong_process_kind"):
                self.cli("client","stop",*args)
            with self.assertRaisesRegex(Problem, "invalid_console_command"):
                self.cli("server","command",*args,"list\nstop")
            self.cli("server","command",*args,"list")
        finally:
            result = self.cli("server","stop",*args,"--timeout","10")
        self.assertEqual(result["status"],"stopped")
        self.assertIn("list\nstop",Path(result["stdout"]).read_text())
        self.assertFalse(self.cli("list")["runs"])
        self.assertNotIn("argv",self.cli("list","--all")["runs"][0])

    def test_properties(self):
        p = self.game / "server.properties"
        p.write_text("# untouched\nserver-port=25565\nmotd=hello\n")
        args = ["server","config","-C",self.game,"--set","server-port=25569"]
        self.cli(*args)
        self.assertIn("25565", p.read_text())
        self.cli(*args,"--apply")
        self.assertIn("25569", p.read_text())
        self.assertIn("# untouched", p.read_text())

if __name__ == "__main__":
    unittest.main()
