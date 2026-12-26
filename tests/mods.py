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
        self.jar("a.jar", "a", "lib", provides=["alias"], depends={"lib": ">=2"})
        self.jar("b.jar", "b", "lib", depends={"alias": "*"})
        self.jar("c.jar.disabled", "c")
        self.assertEqual(self.cli("inspect")["target"]["loader"], "fabric")
        self.assertEqual(self.cli("mods", "--id", "alias")["rows"][0]["aliases"], ["alias"])
        self.assertEqual(self.cli("mods", "--id", "lib")["total"], 2)
        alias = self.cli("mods", "--deps", "alias")
        self.assertEqual(alias["resolved"]["aliasOf"], "a")
        self.assertEqual(alias["rows"][0]["to"], "lib")
        dest = self.root/"empty"
        dest.mkdir()
        delta = self.cli("mods", "--diff", dest, "--id", "alias")
        self.assertEqual(delta["rows"][0]["before"][0]["aliasOf"], "a")
        self.assertEqual(self.cli("mods", "--diff", dest, "--top-level")["total"], 2)
        self.assertEqual(self.cli("mods", "--id", "c", "--all")["disabled"], 1)
        self.assertEqual(self.cli("mods", "--issues")["rows"], [])
        self.assertEqual(self.cli("mods", "--deps", "a")["rows"][0]["status"], "ok")
        self.assertEqual(self.cli("mods", "--jar", "mods/b.jar")["declarations"][0]["modId"], "b")

    def test_nonstandard_description(self):
        with zipfile.ZipFile(self.mods/"demo.jar", "w") as z:
            z.writestr("fabric.mod.json", '{"id":"demo","description":"first\nnext","version":"1"}')
        found = self.cli("mods", "--id", "demo")
        self.assertEqual(found["total"], 1)
        self.assertEqual(found["issues"][0]["line"], 1)
        self.assertEqual(found["issues"][0]["code"], "nonstandard_json")

    def test_ranges_are_not_silently_rewritten(self):
        neo = self.root/"neo"
        (neo/"mods").mkdir(parents=True)
        with zipfile.ZipFile(neo/"mods/example.jar", "w") as jar:
            jar.writestr("META-INF/neoforge.mods.toml",
                         '[[mods]]\nmodId="example"\nversion="1"\n'
                         '[[dependencies.example]]\nmodId="minecraft"\nversionRange=">=1.20 <=1.21"')
        report = self.cli("mods", "-C", neo, "--issues", "--loader", "neoforge", "--mc", "1.21")
        self.assertEqual(report["rows"][0]["rawRange"], ">=1.20 <=1.21")
        self.assertEqual(report["dependencyCheck"]["status"], "unverified")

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
        self.assertEqual(result["dependencyCheck"]["status"], "findings")
        self.assertEqual(result["coverage"], "partial")
        self.assertEqual(result["rows"][0]["status"], "duplicate")
        with self.assertRaisesRegex(Problem, "unknown_mod_id"):
            self.cli("mods", "--deps", "unknown")
        dest = self.root/"other"
        dest.mkdir()
        self.assertEqual(self.cli("mods", "--diff", dest)["total"], 2)


if __name__ == "__main__":
    unittest.main()
