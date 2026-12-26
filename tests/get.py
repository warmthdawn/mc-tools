"""Offline catalog, manifest, digest and conflict tests. All bytes are synthetic."""
import hashlib
import json
import os
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/"src"))
from common import Problem, network
from get import info, providers
import mcget


class Content(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.game = self.root / "game"
        self.game.mkdir()
        env = patch.dict(os.environ, MCTOOLS_CACHE=str(self.root/"cache"))
        env.start()
        self.addCleanup(env.stop)
        self.jar = self.root/"renamed.jar"
        with zipfile.ZipFile(self.jar, "w") as z:
            z.writestr("fabric.mod.json", json.dumps({
                "id":"demo", "version":"1.0", "contact":{"sources":"https://example.org/project"}}))
        self.sha = hashlib.sha512(self.jar.read_bytes()).hexdigest()
        self.sha1 = hashlib.sha1(self.jar.read_bytes()).hexdigest()
        providers.identity.cache_clear()
        self.addCleanup(providers.identity.cache_clear)
        for algo, digest in (("sha1", self.sha1), ("sha512", self.sha)):
            obj = network.object_path(algo, digest)
            obj.parent.mkdir(parents=True, exist_ok=True)
            obj.write_bytes(self.jar.read_bytes())
        self.pack = self.root/"modrinth.index.json"
        self.pack.write_text(json.dumps({"formatVersion":1, "game":"minecraft",
            "dependencies":{"minecraft":"1.20.1", "fabric-loader":"0.14.23"},
            "files":[{"path":"mods/demo.jar","hashes":{"sha512":self.sha},
                "fileSize":self.jar.stat().st_size,
                "downloads":["https://cdn.modrinth.com/data/abc/versions/def/demo.jar"]}]}))

    def invoke(self, *args):
        with patch.object(sys, "argv", ["mcget", *map(str, args)]):
            return mcget.run(mcget.parse())

    def plan(self):
        return self.invoke("plan", "-C", self.game, "--from", self.pack, "--offline")

    def test_publish(self):
        plan = self.plan()
        self.assertEqual(plan["add"], 1)
        self.assertEqual(list(self.game.iterdir()), [])
        self.invoke("apply", plan["plan"])
        new = self.game/"mods/demo.jar"
        self.assertEqual(new.read_bytes(), self.jar.read_bytes())
        new.rename(new.with_name("other.jar"))
        self.assertEqual(self.plan()["keep"], 1)
        with self.assertRaisesRegex(Problem, "stale_plan"):
            self.invoke("apply", plan["plan"])

    def test_cache_drift(self):
        plan = self.plan()
        network.object_path("sha512", self.sha).write_bytes(b"changed")
        with self.assertRaisesRegex(Problem, "cache_changed"):
            self.invoke("apply", plan["plan"])
        self.assertEqual(list(self.game.iterdir()), [])

    def test_identity(self):
        with patch.object(network, "api") as api:
            local = info.identify(self.jar, None)
            self.assertEqual(local["declarations"][0]["modId"], "demo")
            self.assertEqual(local["links"][0]["kind"], "sources")
            api.assert_not_called()
            api.return_value = {"project_id":"pid","id":"vid","files":[{"hashes":{"sha512":self.sha}}]}
            self.assertEqual(info.identify(self.jar, "mr")["relation"], "verified")
            fp = info.curse_fingerprint(self.jar)
            row = {"fileFingerprint":fp, "gameId":432, "id":3, "modId":4}
            api.return_value = {"data":{"exactMatches":[{"file":row}]}}
            self.assertEqual(info.identify(self.jar, "cf")["relation"], "candidate")
            row["hashes"] = [{"algo":1,"value":self.sha1}]
            self.assertEqual(info.identify(self.jar, "cf")["relation"], "verified")

    def test_cf_pinned_subset(self):
        self.pack.write_text(json.dumps({"manifestType":"minecraftModpack","manifestVersion":1,
            "minecraft":{"version":"1.20.1","modLoaders":[{"id":"fabric-0.14.23"}]},
            "files":[{"projectID":4,"fileID":3},{"projectID":100,"fileID":200}]}))
        def api(src, path, **params):
            self.assertEqual(src, "cf")
            if path == "mods/4":
                return {"data":{"gameId":432,"id":4,"slug":"demo","classId":6}}
            self.assertEqual(path, "mods/4/files/3")
            return {"data":{"modId":4,"id":3,"displayName":"Demo","releaseType":1,
                            "fileLength":self.jar.stat().st_size,"fileName":"demo.jar",
                            "hashes":[{"algo":1,"value":self.sha1}],
                            "downloadUrl":"https://edge.forgecdn.net/demo.jar"}}
        with patch.object(network, "api", api):
            result = self.invoke("plan", "-C", self.game, "--from", self.pack, "cf:4")
        self.assertEqual([f["version"] for f in result["files"]], ["3"])

    def test_link_extraction(self):
        body = ('<title>Demo - MC百科</title><a href="//link.mcmod.cn/target/'
                'aHR0cHM6Ly9leGFtcGxlLm9yZw=="><svg class="common-linkicon-official"></svg></a>')
        with patch.object(info, "page", return_value=body):
            self.assertEqual(info.project("mcmod:25", 5)["links"][0]["url"], "https://example.org")

if __name__ == "__main__":
    unittest.main()
