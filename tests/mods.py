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
from common import Problem, declarations, network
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
        self.assertEqual(self.cli("mods", "--why", "a")["rows"][0]["to"], "alias")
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

    def test_declared_containers_and_loader_specific_metadata(self):
        def archive(entries):
            stream = io.BytesIO()
            with zipfile.ZipFile(stream, "w") as jar:
                for name, data in entries.items():
                    jar.writestr(name, data)
            return stream.getvalue()

        def wrap(blob):
            return archive({declarations.JARJAR: '{"jars":[{"path":"lib.jar"}]}', "lib.jar": blob})

        root = self.root / "forge"
        folder = root / "mods"
        folder.mkdir(parents=True)
        both = {declarations.FORGE: '[[mods]]\nmodId="demo"\nversion="1"\n'
                '[[dependencies.demo]]\nmodId="lib"\nversionRange="[1.2-forge,)"',
                declarations.NEOFORGE: '[[mods]]\nmodId="new"\nversion="2"'}
        (folder / "multi.jar").write_bytes(archive(both))
        child = archive({declarations.FORGE: '[[mods]]\nmodId="lib"\nversion="1.2-forge"'})
        outer = folder / "container.jar"
        outer.write_bytes(wrap(wrap(child)))
        args = ("mods", "-C", root, "--loader", "forge")
        row = self.cli(*args, "--deps", "demo")["rows"][0]
        self.assertEqual(row["status"], "ok")
        self.assertEqual(row["found"][0]["via"], "lib.jar!/lib.jar")
        self.assertEqual(self.cli(*args, "--id", "lib")["total"], 1)
        neo = self.cli("mods", "-C", root, "--loader", "neoforge", "--id", "new")
        self.assertEqual(neo["total"], 1)
        for data in (wrap(wrap(wrap(wrap(child)))), wrap(b"bad")):
            outer.write_bytes(data)
            check = self.cli(*args, "--issues")
            self.assertEqual(check["dependencyCheck"]["status"], "unverified")
            self.assertEqual(check["rows"][0]["reason"], "incomplete_bundle")
            self.assertEqual(check["rows"][0]["status"], "unknown")

    def test_qualified_versions(self):
        self.assertTrue(declarations.matches("15.3.3-forge", "[15.3.3-forge,)"))
        self.assertFalse(declarations.matches("1.0.0-SNAPSHOT", "(1.0.0-SNAPSHOT,)"))
        self.assertIsNone(declarations.matches("1.0.0-dev", "(1.0.0-alpha,)"))
        self.assertTrue(declarations.matches("1.20.1-2.10", "[1.20.1-2.9,)"))
        self.assertTrue(declarations.matches("47.4.20", "[46,47.1.3],[47.1.43,)"))
        self.assertFalse(declarations.matches("47.1.5", "[46,47.1.3],[47.1.43,)"))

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
