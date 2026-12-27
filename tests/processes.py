import os
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]/"src"))
import mcenv
from common import Problem
from env import diagnostics, jvm, setup_client, setup_server, supervisor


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

    def test_inherited_profile_filters_the_actual_client_jar(self):
        # NeoForge's normal launcher profile inherits the vanilla JAR. The game
        # version label and BootstrapLauncher's ignore list need different names.
        shared = self.game.parent / "shared"
        name = "neoforge-21.1.251"
        for version, spec in [
            ("1.21.1", {"assetIndex": {"id": "17"}, "javaVersion": {"majorVersion": 21},
                        "arguments": {"game": ["--version", "${version_name}"],
                                      "jvm": ["-cp", "${classpath}"]}}),
            (name, {"inheritsFrom": "1.21.1", "mainClass": "cpw.mods.bootstraplauncher.BootstrapLauncher",
                    "arguments": {"game": ["--fml.neoForgeVersion", "21.1.251", "--fml.mcVersion",
                                           "1.21.1", "--launchTarget", "forgeclient"],
                                  "jvm": ["-DignoreList=client-extra,${version_name}.jar"]}}),
        ]:
            folder = shared / "versions" / version
            folder.mkdir(parents=True)
            (folder / (version + ".json")).write_text(json.dumps({"id": version, **spec}))
        (shared / "versions/1.21.1/1.21.1.jar").touch()
        (shared / "assets/indexes").mkdir(parents=True)
        (shared / "assets/indexes/17.json").write_text("{}")
        init = self.cli("client", "init", "-C", self.game, "--from", folder)
        self.assertEqual(init["dependencies"], {"neoforge": "21.1.251"})
        with patch("env.jvm.select", return_value={"major": 21}) as select:
            for filename in ["1.21.1.jar", name + ".jar"]:
                if filename.startswith(name):
                    (folder / filename).touch()
                plan = self.cli("client", "plan", "-C", self.game, "--details")
                select.assert_called_with(21, None)
                self.assertEqual(plan["missingCount"], 0)
                self.assertEqual(plan["launchTarget"], "forgeclient")
                self.assertIn("-DignoreList=client-extra," + filename, plan["jvm"])
                self.assertEqual(plan["game"][:2], ["--version", name])
                self.assertNotIn("--disableMultiplayer", plan["game"])

    def test_neoforge_host_uses_only_the_declared_platform(self):
        build = self.game.parent/"build"
        build.mkdir()
        profile = self.game/".mcenv.json"
        def select(mc):
            profile.write_text(json.dumps({"minecraftVersion":mc,"dependencies":{"neoforge":"21.1.251"}}))
        with zipfile.ZipFile(build/"mcbench-neoforge-1.21.1.jar","w") as z:
            z.writestr("META-INF/neoforge.mods.toml",'[[mods]]\nmodId="mcbench"\nversion="0.1.0"')
        args=["host","-C",self.game]
        with patch("env.setup_client.BUILD",build):
            select("1.21")
            with self.assertRaisesRegex(Problem,"unsupported_host_target"):
                self.cli(*args,"--install")
            select("1.21.1")
            self.assertTrue(self.cli(*args)["supported"])
            with self.assertRaisesRegex(Problem,"extension_target_mismatch"):
                self.cli(*args,"--install","--extension","gtceu")
            self.assertFalse((self.game/"mods").exists())
            self.cli(*args,"--install")
            self.assertEqual((self.game/"mods/mcbench.jar").read_bytes(),
                             (build/"mcbench-neoforge-1.21.1.jar").read_bytes())

    def test_host_reports_loader_ranges_before_installing_and_can_still_uninstall(self):
        profile = self.game/".mcenv.json"
        args = ["host","-C",self.game]
        def select(mc, loader, version):
            profile.write_text(json.dumps({"minecraftVersion":mc,"dependencies":{loader:version}}))
        for mc,loader,version,expected in [
            ("1.21.1","neoforge","21.0.167","[21.1,21.2)"),
            ("1.21.1","neoforge","21.2.0","[21.1,21.2)"),
            ("1.20.1","forge","48.0.0","[47,48)"),
        ]:
            select(mc,loader,version)
            result = self.cli(*args,"--extension","jei")
            self.assertFalse(result["supported"])
            self.assertEqual(result["loaderRange"],expected)
            self.assertFalse(result["extensionTargets"]["jei"]["targetMatches"])
            self.assertEqual(result["extensions"],[])
            for action in ("--install","--upgrade"):
                with self.assertRaisesRegex(Problem,"unsupported_host_target"):
                    self.cli(*args,action)
            self.assertFalse((self.game/"mods").exists())
        build = self.game.parent/"build"
        build.mkdir()
        with zipfile.ZipFile(build/"mcbench.jar","w") as z:
            z.writestr("META-INF/mods.toml",'[[mods]]\nmodId="mcbench"\nversion="0.1.0"')
        with patch("env.setup_client.BUILD",build):
            select("1.20.1","forge",None)
            self.assertIsNone(self.cli(*args)["supported"])
            self.assertEqual(self.cli(*args,"--install")["notices"][0]["code"],"unverified_range")
            select("1.20.1","forge","48.0.0")
            self.assertEqual(len(self.cli(*args,"--uninstall")["removed"]),1)

    def test_host_upgrades_rollback_and_interruption_preserve_unowned_files(self):
        from common import canonical, instance
        from env.hostfiles import Installation
        build = self.game.parent/"build"
        build.mkdir()
        (self.game/".mcenv.json").write_text('{"minecraftVersion":"1.20.1","dependencies":{"forge":"47.4.20"}}')
        args=["host","-C",self.game]
        def release(version):
            for file,mod in (("mcbench.jar","mcbench"),("mcbench-crt.jar","mcbench_crt")):
                with zipfile.ZipFile(build/file,"w") as z:
                    z.writestr("META-INF/mods.toml",f'[[mods]]\nmodId="{mod}"\nversion="{version}"')
        release("1")
        core = self.game/"mods/mcbench.jar"
        extension = self.game/"mods/mcbench-crt.jar"
        with patch("env.setup_client.BUILD",build):
            self.cli(*args,"--install","--extension","crt")
            self.assertEqual(self.cli(*args)["managed"],["mcbench-crt.jar","mcbench.jar"])
            previous = (core.read_bytes(),extension.read_bytes())
            release("2")
            with self.assertRaisesRegex(Problem,"host_file_conflict"):
                self.cli(*args,"--install")
            self.assertEqual(len(self.cli(*args,"--upgrade")["updated"]),2)
            self.assertEqual(core.read_bytes(),(build/"mcbench.jar").read_bytes())
            self.assertEqual(self.cli(*args,"--upgrade")["updated"],[])
            self.cli(*args,"--rollback")
            self.assertEqual((core.read_bytes(),extension.read_bytes()),previous)
            # Emulate the writer dying after one of two archives was replaced.
            record = Installation(self.game,instance.inspect(self.game))
            record.file.write_bytes(canonical({**record.state,"pending":record.state["previous"]}))
            extension.write_bytes((build/"mcbench-crt.jar").read_bytes())
            with self.assertRaisesRegex(Problem,"host_update_interrupted"):
                self.cli(*args,"--upgrade")
            self.assertTrue(self.cli(*args,"--rollback")["recovered"])
            self.assertEqual((core.read_bytes(),extension.read_bytes()),previous)
            extension.write_bytes(b"manual")
            for action in ("--upgrade","--rollback","--uninstall"):
                with self.assertRaisesRegex(Problem,"host_file_conflict"):
                    self.cli(*args,action)
            self.assertEqual(extension.read_bytes(),b"manual")
            self.assertEqual(core.read_bytes(),previous[0])
            extension.write_bytes(previous[1])
            other=self.game/"mods/external.jar"
            other.write_bytes(b"external")
            self.assertEqual(len(self.cli(*args,"--uninstall")["removed"]),2)
            self.assertEqual(other.read_bytes(),b"external")
            self.cli(*args,"--rollback")
            self.assertEqual((core.read_bytes(),extension.read_bytes()),previous)

    def test_host_checks_declared_ids_before_installing_anything(self):
        build = self.game.parent/"build"
        build.mkdir()
        mods = self.game/"mods"
        mods.mkdir()
        (self.game/".mcenv.json").write_text('{"minecraftVersion":"1.20.1","dependencies":{"forge":"47.4.20"}}')

        def jar(path, key, version, dependency=""):
            with zipfile.ZipFile(path, "w") as z:
                z.writestr("META-INF/mods.toml", f'[[mods]]\nmodId="{key}"\nversion="{version}"\n'+dependency)

        jar(build/"mcbench.jar","mcbench","0.1.0")
        jar(build/"mcbench-crt.jar","mcbench_crt","0.1.0",
            '[[dependencies.mcbench_crt]]\nmodId="crafttweaker"\nmandatory=true\nversionRange="[14,15)"')
        jar(mods/"crafttweaker.jar","not_the_mod","14.1")
        jar(mods/"real.jar.disabled","crafttweaker","14.1")
        args = ["host","-C",self.game,"--install","--extension","crt"]
        with patch("env.setup_client.BUILD",build):
            def report():
                return self.cli("host","-C",self.game,"--extension","crt")["extensionTargets"]["crt"]
            self.assertTrue(report()["targetMatches"])
            self.assertEqual(report()["mods"]["crafttweaker"], {"requires":"[14,15)","found":[],"status":"missing"})
            with self.assertRaisesRegex(Problem,"extension_dependencies_missing") as err:
                self.cli(*args)
            self.assertEqual(err.exception.detail["missing"], ["crafttweaker"])
            self.assertFalse((mods/"mcbench.jar").exists())
            jar(mods/"renamed.jar","crafttweaker","13.0")
            self.assertEqual(report()["mods"]["crafttweaker"]["status"],"mismatch")
            with self.assertRaisesRegex(Problem,"version_constraint"):
                self.cli(*args)
            self.assertFalse((mods/"mcbench.jar").exists())
            jar(mods/"renamed.jar","crafttweaker","14.0.59.custom")
            self.assertEqual(report()["mods"]["crafttweaker"]["status"],"unknown")
            result = self.cli(*args)
            self.assertEqual(len(result["added"]), 2)
            self.assertEqual(result["notices"][0]["code"], "unverified_range")
            self.assertEqual(result["notices"][0]["found"], ["14.0.59.custom"])
            self.assertEqual(self.cli(*args)["added"], [])
            (mods/"mcbench.jar").write_bytes(b"changed")
            with self.assertRaisesRegex(Problem,"host_file_conflict"):
                self.cli(*args)
            self.assertEqual((mods/"mcbench.jar").read_bytes(),b"changed")

    def test_host_install_and_launch_find_renamed_id(self):
        from argparse import Namespace
        build = self.game.parent/"build"
        build.mkdir()
        mods = self.game/"mods"
        mods.mkdir()
        (self.game/".mcenv.json").write_text('{"minecraftVersion":"1.20.1","dependencies":{"forge":"47.4.20"}}')
        with zipfile.ZipFile(build/"mcbench.jar","w") as z:
            z.writestr("META-INF/mods.toml", '[[mods]]\nmodId="mcbench"\nversion="0.1.0"')
        renamed = mods/"renamed.jar"
        renamed.write_bytes((build/"mcbench.jar").read_bytes())
        args = ["host","-C",self.game]
        with patch("env.setup_client.BUILD",build):
            self.assertEqual(self.cli(*args)["installed"], ["renamed.jar"])
            self.assertEqual(self.cli(*args,"--install")["added"], [])
            self.assertFalse((mods/"mcbench.jar").exists())
            with self.assertRaisesRegex(Problem,"host_not_managed"):
                self.cli(*args,"--uninstall")
            if os.name == "posix":
                self.assertTrue(setup_client.configure(self.game,Namespace(bench=True,jvm=[])))
            with zipfile.ZipFile(renamed, "a") as z:
                z.writestr("extra", "different build")
            with self.assertRaisesRegex(Problem, "host_file_conflict"):
                self.cli(*args,"--install")
            (mods/"other.jar").write_bytes(renamed.read_bytes())
            with self.assertRaisesRegex(Problem, "duplicate_mod_id"):
                self.cli(*args,"--install")
            self.assertFalse((mods/"mcbench.jar").exists())

    @unittest.skipUnless(os.name=="posix", "Host sessions use local sockets")
    def test_project_plugins_are_per_launch_and_not_run_by_dry_checks(self):
        from argparse import Namespace
        from env import profiles
        build = self.game.parent/"build"
        (build/"deps").mkdir(parents=True)
        mods = self.game/"mods"
        mods.mkdir()
        (self.game/".mcenv.json").write_text('{"minecraftVersion":"1.20.1","dependencies":{"forge":"47.4.20"}}')
        with zipfile.ZipFile(mods/"renamed.jar","w") as z:
            z.writestr("META-INF/mods.toml", '[[mods]]\nmodId="mcbench"\nversion="0.1.0"')
            z.writestr("dev/mcbenchbridge/NodeWorker.class", b"")
        with zipfile.ZipFile(build/"mcbench-plugins.jar","w") as z:
            z.writestr("mcbench-libs.txt", "lib.jar\n")
        with patch("env.setup_client.BUILD",build):
            with self.assertRaisesRegex(Problem,"plugins_require_bench"):
                setup_client.configure(self.game,Namespace(bench=False,plugins=True,jvm=[]))
            ordinary=Namespace(bench=True,plugins=True,jvm=[])
            setup_client.configure(self.game,ordinary)
            self.assertTrue(any(v.startswith("-Dmcbench.node=") for v in ordinary.jvm))
            self.assertFalse(any(v.startswith(("-javaagent:", "-Dmcbench.startup=")) for v in ordinary.jvm))
            with self.assertRaisesRegex(Problem,"startup_requires_plugins"):
                setup_client.configure(self.game,Namespace(bench=True,plugins=None,startup_plugins=True,jvm=[]))
            with self.assertRaisesRegex(Problem,"plugin_runtime_missing"):
                setup_client.configure(self.game,Namespace(bench=True,plugins=True,startup_plugins=True,jvm=[]))
            (build/"deps/lib.jar").touch()
            with patch.object(sys,"argv",["mcenv","client","plan","--bench","--plugins","--startup-plugins","--save"]):
                opts,profile=profiles.prepare(mcenv.parse(),self.game,"forge")
            setup_client.configure(self.game,opts)
            self.assertIn("-Dmcbench.plugins="+str(self.game/".mcbench/plugins"),opts.jvm)
            checked,excluded=jvm.without_agents(opts,opts.jvm)
            self.assertNotIn(opts.plugin_agent,checked)
            self.assertEqual(excluded,["mcbench-plugins"])
            self.assertIn(opts.plugin_agent,opts.jvm)
            profiles.finish(profile)
            self.assertEqual(json.loads(profile[0].read_text())["jvm"],[])
            external=self.game.parent/"trusted project"
            external.mkdir()
            with patch.object(sys,"argv",["mcenv","server","plan","--bench","--plugins",str(external)]):
                opt=mcenv.parse()
            setup_client.configure(self.game,opt)
            self.assertIn("-Dmcbench.plugins="+str(external),opt.jvm)
            linked=self.game/"link"
            linked.symlink_to(external)
            with self.assertRaisesRegex(Problem,"invalid_plugins_directory"):
                setup_client.configure(self.game,Namespace(bench=True,plugins=str(linked),jvm=[]))
            off=Namespace(bench=True,plugins=None,jvm=[])
            setup_client.configure(self.game,off)
            self.assertFalse(any("plugins" in flag for flag in off.jvm))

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

    def test_managed_diagnostics(self):
        (self.game/"logs").mkdir()
        log = self.game/"logs/latest.log"
        log.write_text("[old/ERROR] obsolete\n")
        (self.game/"crash-reports").mkdir()
        (self.game/"crash-reports/old.txt").write_text("old crash\n")
        program = """from pathlib import Path
import sys
print('[main/INFO] setup')
print('[main/ERROR] first error accessToken=hidden')
print('Caused by: IllegalStateException: details')
for n in range(300): print('  at demo.method(Demo.java:%s)' % n)
print('[main/INFO] shutting down')
print('warning followed by fatal\\nlast stderr --password "two words"',file=sys.stderr)
with open('logs/latest.log','a') as f: f.write('[main/ERROR] appended\\n  Suppressed: nested\\n')
Path('crash-reports/new.txt').write_text('report start\\ncontext\\nreport end')
sys.exit(4)"""
        state = supervisor.spawn(self.game,[sys.executable,"-u","-c",program],{})
        args = ["-C",self.game,"--run-id",state["runId"]]
        with self.assertRaises(Problem) as err:
            self.cli("server","wait",*args,"--timeout","5")
        details = err.exception.detail["current"]["diagnostic"]
        self.assertTrue(details["complete"])
        self.assertEqual(details, self.cli("server","status",*args)["diagnostic"])
        messages = {s["source"]:"".join(b["text"] for b in s["blocks"]) for s in details["sources"]}
        self.assertFalse(any(row.get("mayIncludeEarlier") for row in details["sources"]))
        self.assertNotIn("old crash",str(details))
        self.assertNotIn("obsolete",str(details))
        self.assertNotIn("two words",str(details))
        self.assertNotIn("hidden",str(details))
        self.assertIn("first error",messages["stdout"])
        self.assertIn("Caused by",messages["stdout"])
        self.assertIn("Demo.java:299",messages["stdout"])
        self.assertIn("last stderr",messages["stderr"])
        self.assertIn("Suppressed: nested",messages["logs/latest.log"])
        self.assertIn("report end",messages["crash-reports/new.txt"])
        self.assertNotIn("shutting down",messages["stdout"])
        log.write_text("rotated")
        later = supervisor.spawn(self.game,[sys.executable,"-c","print('different')"],{})
        supervisor.wait(supervisor.directory(self.game),later["runId"],5)
        self.assertEqual(details,self.cli("diagnose",*args)["diagnostic"])
        full = self.cli("diagnose",*args,"--full","--source","stdout")
        self.assertIn("shutting down",str(full))
        with self.assertRaisesRegex(Problem,"unknown_diagnostic_source"):
            self.cli("diagnose",*args,"--source","../state.json")

    def test_rewritten_log_with_same_boundary_keeps_the_first_failure(self):
        log = self.game/"logs/kubejs/server.log"
        log.parent.mkdir(parents=True)
        repeated = "  at demo.sameFrame(Demo.java:555)\n"*148
        log.write_text("[main/ERROR] old abc\n"+repeated)
        new = "[main/ERROR] new xyz\n"+repeated+"[main/INFO] closing\n"
        script = "from pathlib import Path\nPath('logs/kubejs/server.log').write_text("+repr(new)+")\nraise SystemExit(1)"
        state = supervisor.spawn(self.game,[sys.executable,"-c",script],{})
        supervisor.wait(supervisor.directory(self.game),state["runId"],5)
        log.write_text("later run")
        for detail in ([],["--full"]):
            result = self.cli("diagnose","-C",self.game,"--run-id",state["runId"],
                              "--source","logs/kubejs/server.log",*detail)["diagnostic"]
            self.assertTrue(result["complete"])
            row, = result["sources"]
            self.assertEqual(row["startByte"],0)
            self.assertTrue(row["mayIncludeEarlier"])
            self.assertTrue(row["blocks"][0]["text"].startswith("[main/ERROR] new xyz"))
            self.assertNotIn("old abc",str(result))
            if detail:
                self.assertEqual(row["blocks"][0]["text"],new)

    def test_missing_baseline_keeps_the_whole_log_and_marks_its_scope(self):
        log = self.game/"logs/latest.log"
        log.parent.mkdir()
        log.write_text("[main/ERROR] earlier or current\n")
        with patch.object(diagnostics,"prefix_digest",return_value=None):
            baseline = diagnostics.snapshot(self.game)
        box = self.game/"run"
        box.mkdir()
        (box/"before.json").write_text(json.dumps(baseline))
        for frozen in (False,True):
            if frozen:
                diagnostics.finish(self.game,box,{},[])
            row, = diagnostics.report(self.game,box)["sources"]
            self.assertTrue(row["mayIncludeEarlier"])
            self.assertEqual(row["blocks"][0]["text"],log.read_text())

    def test_diagnostic_evidence(self):
        (self.game/"logs").mkdir()
        log = self.game/"logs/latest.log"
        log.write_text('first\n[main/ERROR] --accessToken, private\nlast')
        (self.game/"logs/bad.log").symlink_to(log)
        with patch.object(diagnostics, "INLINE", 8):
            d = self.cli("diagnose","-C",self.game,"--local","--full")["diagnostic"]
        self.assertEqual(len(d["sources"]),1)
        self.assertEqual(Path(d["sources"][0]["file"]).read_text(),'first\n[main/ERROR] --accessToken, <redacted>\nlast')
        with self.assertRaisesRegex(Problem,"installer_failed") as err:
            setup_server.installer_failure("forge",1,["start", "Reason: "+"x"*90000, "end"])
        self.assertEqual(len(err.exception.detail["diagnostic"]["console"]),90018)
        self.assertNotIn("secret material",jvm.redact('{"accessToken":"secret material"}'))

    def test_large_evidence_does_not_lose_the_tail(self):
        (self.game/"logs").mkdir()
        log = self.game/"logs/latest.log"
        log.write_text("[main/INFO] normal\n"*5000 + "[main/ERROR] fail\n" +
                       "at demo.method(a.java:99)\n"*300 + "Caused by: nested --client_id secretId\n")
        with patch.object(diagnostics, "INLINE", 1024):
            row = diagnostics.report(self.game)["sources"][0]
            self.assertEqual(row["firstLine"], 5001)
            self.assertEqual(row["lines"], 5302)
            content = Path(row["file"]).read_bytes()
            self.assertEqual(len(content), row["bytes"])
            self.assertNotIn(b"secretId", content)
            self.assertTrue(content.endswith(b"Caused by: nested --client_id <redacted>\n"))
            log.write_text("[main/INFO] normal\n"*5000 + "[main/ERROR] small\n")
            part = diagnostics.report(self.game)["sources"][0]["blocks"][0]
            self.assertEqual(part, {"line":5001,"text":"[main/ERROR] small\n"})
        self.assertNotIn("secretId", jvm.redact('session_id="secretId"'))
        self.assertNotIn("secretId", jvm.redact("https://user:secretId@example.com"))
        self.assertEqual(diagnostics.clean("normal", [""]), "normal")

    def test_repeated_error_evidence(self):
        (self.game/"logs").mkdir()
        body = " [main/ERROR] msg\n  at demo.method(Demo.java:1)\n"
        text = "[12:00:00]" + body + "[12:00:01]" + body + "[12:00:02]" + body.replace(":1)",":2)")
        (self.game/"logs/latest.log").write_text(text)
        blocks = diagnostics.report(self.game)["sources"][0]["blocks"]
        self.assertEqual(len(blocks), 2)
        self.assertEqual(blocks[0]["repeats"], [[3,"[12:00:01]"]])
        self.assertEqual(blocks[1]["line"], 5)
        self.assertEqual(diagnostics.report(self.game, full=True)["sources"][0]["blocks"][0]["text"], text)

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
