"""Smoke-load the Host through the actual Forge data loader in a fresh temporary directory."""
import argparse
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT/"src"))
from env import client, jvm


def run():
    p = argparse.ArgumentParser()
    p.add_argument("--pack", default=os.environ.get("MC_PACK"), help="installed Forge 1.20.1 version directory")
    p.add_argument("--java", default=os.environ.get("JAVA_HOME"))
    p.add_argument("--virtual", action="store_true")
    args = p.parse_args()
    if not args.pack:
        p.error("set MC_PACK or pass --pack")
    source = argparse.Namespace(directory=args.pack,root=None,version=None)
    _, home, layers = client.profile_chain(source)
    version = layers[-1][0]
    with tempfile.TemporaryDirectory(prefix="forge-data-") as scratch:
        game = Path(scratch)
        opt = argparse.Namespace(directory=scratch, root=str(home), version=version, details=False, java=args.java,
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
        (game/"mods").mkdir()
        (game/"config").mkdir()
        (game/"config/fml.toml").write_text("earlyWindowControl = false\nversionCheck = false\n")
        shutil.copyfile(ROOT/"build/mcbench.jar",game/"mods/mcbench.jar")
        idx = argv.index("--launchTarget")
        if argv[idx+1]!="forgeclient":
            raise RuntimeError("Expected a standard Forge client profile")
        # Supply only the loader's own version coordinates to net.minecraft.data.Main.
        forge = []
        for flag in ["--fml.forgeVersion","--fml.mcVersion","--fml.forgeGroup","--fml.mcpVersion"]:
            forge.extend([flag,argv[argv.index(flag)+1]])
        flags = argv[:klass]
        if args.virtual:
            flags.extend(["-Dmcbench.virtual=true","-Dmcbench.dir="+str(game/"session"),
                          "-javaagent:"+str(ROOT/"build/mcbench-input.jar")])
        cmd = [java,*flags,"-Djava.awt.headless=true",result["mainClass"],"--launchTarget","mcbenchdata",
               *forge,"--gameDir",str(game),"--mod","mcbench","--all","--output",str(game/"output")]
        proc = subprocess.run(cmd,cwd=game,env=jvm.clean_env(),capture_output=True,text=True,timeout=120)
        log = proc.stdout+proc.stderr
        if proc.returncode or "ERROR" in log or "MCBENCH-DATA-OK" not in log:
            print(log[-4600:],file=sys.stderr)
            raise SystemExit(1)
        print(log[-1150:])
        print("OK: Forge",result["loaderVersion"],"data bootstrap with MC Bench")


if __name__=="__main__":
    run()
