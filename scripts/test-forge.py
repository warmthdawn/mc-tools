"""Smoke-load the Host through the actual Forge data loader in a fresh temporary directory."""
import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT/"src"))
from env import client, jvm, setup_client


def run():
    p = argparse.ArgumentParser()
    p.add_argument("--pack", default=os.environ.get("MC_PACK"), help="installed Forge 1.20.1 version directory")
    p.add_argument("--java", default=os.environ.get("JAVA_HOME"))
    p.add_argument("--virtual", action="store_true")
    p.add_argument("--scripts", action="store_true", help="load the trusted KubeJS and CraftTweaker mods in isolation")
    p.add_argument("--create", action="store_true", help="load Create and check real processing outputs")
    p.add_argument("--viewers", action="store_true", help="check JEI and EMI adapter registration")
    p.add_argument("--serve", type=int, metavar="SECONDS", help="serve these test data for up to 3600 seconds")
    args = p.parse_args()
    if args.serve is not None and not 1 <= args.serve <= 3600:
        p.error("--serve must be within 1..3600")
    if not args.pack:
        p.error("set MC_PACK or pass --pack")
    source = argparse.Namespace(directory=args.pack,root=None,version=None)
    origin, home, layers = client.profile_chain(source)
    version = layers[-1][0]
    with tempfile.TemporaryDirectory(prefix="forge-data-",dir="/tmp" if args.serve and sys.platform=="darwin" else None) as scratch:
        game = Path(scratch).resolve()
        if game == origin or origin in game.parents:
            raise AssertionError("Expected an isolated test directory")
        setup_client.initialize(game, argparse.Namespace(source=args.pack, root=None, version=None,
                                                         mc=None, copy=[]))
        opt = argparse.Namespace(directory=str(game), root=str(home), version=version, details=False, java=args.java,
            join_local=None, join=None, server_run_id=None, world=None, game_arg=[], resolution=None, run=False,
            jvm=[], memory="2G", min_memory=None)
        result, argv, natives = client.build(opt, (game, home, layers))
        if result["mc"]!="1.20.1" or result["loader"]!="forge" or result["missingCount"]:
            raise RuntimeError("A complete installed Forge 1.20.1 profile is required")
        java = Path(result["java"]["executable"])
        cp = argv.index("-cp")+1 if "-cp" in argv else argv.index("--class-path")+1
        klass = argv.index(result["mainClass"])
        classes = game/"classes"
        classes.mkdir()
        def command(cmd):
            subprocess.run(cmd,cwd=game,env=jvm.clean_env(),check=True,timeout=60)
        command([java.with_name("javac"),"-proc:none","--release","17","-cp",argv[cp],"-d",str(classes),
                 str(ROOT/"host/test/BenchData.java")])
        service = classes/"META-INF/services/cpw.mods.modlauncher.api.ILaunchHandlerService"
        service.parent.mkdir(parents=True)
        service.write_text("dev.mcbenchtest.BenchData\n")
        test = game/"benchdata.jar"
        command([java.with_name("jar"),"--create","--file",str(test),"-C",str(classes),"."])
        argv[cp]+=os.pathsep+str(test)
        if game not in natives.parents or Path(result["directory"])!=game:
            raise AssertionError("Expected a temporary data directory")
        natives.mkdir(parents=True,exist_ok=True)
        (game/"config").mkdir()
        (game/"config/fml.toml").write_text("earlyWindowControl = false\nversionCheck = false\n")
        extensions, patterns = [], []
        if args.scripts:
            extensions.extend(["kubejs","crt"])
            patterns.extend([r"architectury-9\..*-forge",r"kubejs-forge-2001\.6\.5-.*",
                             r"rhino-forge-2001\.2\..*",r"CraftTweaker-forge-1\.20\.1-14\..*"])
        if args.viewers:
            extensions.extend(["jei","emi"])
            patterns.extend([r"jei-1\.20\.1-forge-15\..*",r"emi-1\.1\..*1\.20\.1.*forge"])
        for pattern in patterns:
            jars = [f for f in (origin/"mods").iterdir() if re.fullmatch(pattern+r"\.jar", f.name, re.I)
                    and f.is_file() and not f.is_symlink()]
            if len(jars)!=1:
                raise RuntimeError("Expected one trusted JAR for "+pattern)
            shutil.copyfile(jars[0],game/"mods"/jars[0].name)
        if args.create:
            create = origin/"mods/create-1.20.1-6.0.8.jar"
            if create.is_symlink() or not create.is_file():
                raise RuntimeError("Expected a trusted Create 6.0.8 JAR")
            with zipfile.ZipFile(ROOT/"build/mcbench-create.jar") as extension:
                for part in ("CreateAdapter", "CreateHud"):
                    extension.getinfo("dev/mcbenchcreate/"+part+".class")
                if b'versionRange="[6.0.8]"' not in extension.read("META-INF/mods.toml"):
                    raise AssertionError("Build the Create extension for the selected test instance")
            dest = game/"mods"/create.name
            shutil.copyfile(create,dest)
            with zipfile.ZipFile(dest) as archive:
                (game/"gravel.json").write_bytes(archive.read("data/create/recipes/crushing/gravel.json"))
                (game/"chocolate.json").write_bytes(archive.read("data/create/recipes/compacting/chocolate.json"))
            candidate = json.loads((game/"gravel.json").read_bytes())
            flint, = [r for r in candidate["results"] if r["item"]=="minecraft:flint"]
            flint["chance"] = 0.25
            (game/"candidate.json").write_text(json.dumps(candidate))
            extensions.append("create")
        setup_client.host(game, argparse.Namespace(install=True, extension=extensions))
        if args.scripts:
            # Compile against the installed Forge bindings only in the disposable game.
            lib = home/"libraries"
            version_id="1.20.1-"+result["loaderVersion"]
            cp_test=[game/"mods/mcbench.jar",*sorted((lib/"net/minecraftforge/forge"/version_id).glob("*.jar")),
                     lib/"net/minecraft/client/1.20.1-20230612.114412/client-1.20.1-20230612.114412-srg.jar",argv[cp]]
            command([java.with_name("javac"),"-proc:none","--release","17","-cp",os.pathsep.join(map(str,cp_test)),
                     "-d",str(classes),str(ROOT/"host/test/ScriptReload.java")])
            entry="dev/mcbench/ScriptReload.class"
            with zipfile.ZipFile(game/"mods/mcbench.jar","a") as test_jar:
                test_jar.write(classes/entry, entry)
        idx = argv.index("--launchTarget")
        if argv[idx+1]!="forgeclient":
            raise RuntimeError("Expected a standard Forge client profile")
        # Supply only the loader's own version coordinates to net.minecraft.data.Main.
        forge = []
        for flag in ["--fml.forgeVersion","--fml.mcVersion","--fml.forgeGroup","--fml.mcpVersion"]:
            forge.extend([flag,argv[argv.index(flag)+1]])
        flags = argv[:klass]
        if args.serve:
            flags.append("-Dmcbench.test.seconds="+str(args.serve))
        if args.scripts:
            # CraftTweaker otherwise attempts to fetch a list of patrons at startup.
            flags.extend(["-Dmcbench.test.scripts=true","-Dhttps.proxyHost=127.0.0.1","-Dhttps.proxyPort=1"])
        if args.create:
            flags.append("-Dmcbench.test.create=true")
        if args.viewers:
            flags.append("-Dmcbench.test.viewers=true")
        if args.virtual:
            flags.extend(["-Dmcbench.virtual=true","-Dmcbench.dir="+str(game/"session"),
                          "-javaagent:"+str(ROOT/"build/mcbench-input.jar")])
        cmd = [java,*flags,"-Djava.awt.headless=true",result["mainClass"],"--launchTarget","mcbenchdata",
               *forge,"--gameDir",str(game),"--mod","mcbench","--all","--output",str(game/"output")]
        with tempfile.TemporaryFile(mode="w+b",dir=game) as log_file:
            with subprocess.Popen(cmd,cwd=game,env=jvm.clean_env(),stdin=subprocess.DEVNULL,
                                  stdout=log_file,stderr=subprocess.STDOUT) as proc:
                try:
                    if args.serve:
                        start = time.monotonic()
                        while not (game/"session/ready").is_file() and proc.poll() is None:
                            if time.monotonic()-start>120:
                                raise RuntimeError("Timed out waiting for the test Host")
                            time.sleep(0.1)
                        if proc.poll() is None:
                            print(f"MCBENCH_DIR={game/'session'}  ({args.serve}s, Ctrl-C to close)", flush=True)
                    proc.wait(timeout=120+(args.serve or 0))
                except KeyboardInterrupt:
                    return
                finally:
                    if proc.poll() is None:
                        proc.terminate()
                        try:
                            proc.wait(timeout=5)
                        except subprocess.TimeoutExpired:
                            proc.kill()
            log_file.seek(0)
            log = log_file.read().decode(errors="replace")
        if proc.returncode or "ERROR" in log or "MCBENCH-DATA-OK" not in log:
            print(log[-4600:],file=sys.stderr)
            raise SystemExit(1)
        if args.create:
            prefix = "MCBENCH Create "
            reports = [json.loads(line[len(prefix):]) for line in log.splitlines() if line.startswith(prefix)]
            for report, chance in zip(reports,(0.1,0.25),strict=True):
                recipe, = report["rows"]
                if recipe["outputCoverage"]!={"items":"reader","fluids":"reader"}:
                    raise AssertionError(report)
                if report["partial"] or recipe["extensions"]["create"]["duration"]!=250 or recipe["outputs"]!=[
                    {"id":"minecraft:sand","count":1,"chance":1.0},
                    {"id":"minecraft:flint","count":1,"chance":chance},
                    {"id":"minecraft:clay_ball","count":1,"chance":0.05}]:
                    raise AssertionError(report)
        for line in log.splitlines():
            if line.startswith("MCBENCH"):
                print(line)
        print("OK: Forge",result["loaderVersion"],"data bootstrap with MC Bench")


if __name__=="__main__":
    run()
