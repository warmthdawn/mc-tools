import io
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/"src"))
from common import Problem, network
import mcenv


class Mods(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name).resolve()
        self.mods = self.root/"mods"
        self.mods.mkdir()
        (self.root/"modrinth.index.json").write_text(json.dumps({
            "formatVersion": 1, "files": [], "game": "minecraft",
            "dependencies": {"minecraft": "1.20.1", "fabric-loader": "0.16.2"}
        }))
        env = patch.dict(os.environ, MC_PACK=str(self.root))
        env.start()
        self.addCleanup(env.stop)

    def cli(self, *args):
        with patch.object(sys, "argv", ["mcenv", *map(str, args)]), patch.object(
            network, "fetch", side_effect=AssertionError("network not allowed")
        ):
            return mcenv.run(mcenv.parse())

    def jar(self, name, mod_id, nested=None, **fields):
        data = {"id": mod_id, "version": "1.2", **fields}
        with zipfile.ZipFile(self.mods/name, "w") as z:
            if nested:
                blob = io.BytesIO()
                with zipfile.ZipFile(blob, "w") as sub:
                    sub.writestr("fabric.mod.json", json.dumps({"id": nested, "version": "2.0"}))
                z.writestr("jars/lib.jar", blob.getvalue())
                data["jars"] = [{"file": "jars/lib.jar"}]
            z.writestr("fabric.mod.json", json.dumps(data))

    def test_providers(self):
        self.jar("a.jar", "a", "lib", name_unused="x", provides=["alias"], depends={"lib": ">=2"})
        self.jar("b.jar", "b", "lib", depends={"alias": "*"})
        self.jar("c.jar.disabled", "c")
        self.assertEqual(self.cli("inspect")["target"]["loader"], "fabric")
        self.assertEqual(self.cli("mods", "--id", "alias")["rows"][0]["aliases"], ["alias"])
        self.assertEqual(self.cli("mods", "--id", "lib")["total"], 2)
        self.assertEqual(self.cli("mods", "--id", "c", "--all")["disabled"], 1)
        self.assertEqual(self.cli("mods", "--issues")["rows"], [])
        self.assertEqual(self.cli("mods", "--deps", "a")["rows"][0]["status"], "ok")
        self.assertEqual(self.cli("mods", "--jar", self.mods/"b.jar")["declarations"][0]["modId"], "b")

    def test_graph(self):
        self.jar("a.jar", "a", depends={"b": "*", "absent": "*"}, recommends={"c": "*"})
        self.jar("b.jar", "b", depends={"a": ">=2"})
        self.jar("c.jar.disabled", "c")
        self.assertEqual(self.cli("mods", "--why", "absent", "--tree")["total"], 3)
        self.assertEqual(self.cli("mods", "--deps", "a", "--optional")["total"], 3)
        self.assertEqual({r["status"] for r in self.cli("mods", "--issues")["rows"]}, {"mismatch", "missing"})
        self.jar("another.jar", "b")
        (self.mods/"corrupt.jar").write_bytes(b"not a zip")
        result = self.cli("mods", "--issues", "--limit", 1)
        self.assertEqual(result["nextOffset"], 1)
        self.assertEqual(result["coverage"], "partial")
        self.assertEqual(result["rows"][0]["status"], "duplicate")
        with self.assertRaisesRegex(Problem, "unknown_mod_id"):
            self.cli("mods", "--deps", "unknown")
        dest = self.root/"other"
        dest.mkdir()
        self.assertEqual(self.cli("mods", "--diff", dest)["total"], 2)


if __name__ == "__main__":
    unittest.main()
