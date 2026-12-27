"""Build-time dependencies for a clean checkout, without a user's launcher or modpack."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import os
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "src"))
from common import file_hash, network
from env import setup_client, setup_server

MC = "1.20.1"
FORGE = "47.4.20"
INSTALLER = f"forge-{MC}-{FORGE}-installer.jar"
URL = f"https://maven.minecraftforge.net/net/minecraftforge/forge/{MC}-{FORGE}/{INSTALLER}"
SHA256 = "0ebcf198609f925e0018842a79473ef74fda78534f86d82f2c0fdb26449c1fa4"
MOD_HOSTS = {"cdn.modrinth.com", "maven.blamejared.com", "maven.ftb.dev"}


def prepare():
    build = ROOT / "build"
    build.mkdir(exist_ok=True)
    home = build / "ci-game"
    if home.exists():
        raise FileExistsError(f"Expected a fresh build directory, found {home}")
    with TemporaryDirectory(dir=build) as work:
        work = Path(work)
        game = work / "forge"
        print("Preparing Minecraft libraries and asset index", flush=True)
        setup_client.vanilla(game, MC, asset_objects=False)
        (game / "launcher_profiles.json").write_text('{"profiles":{},"settings":{}}')
        installer = setup_server.artifact(URL, "sha256", SHA256)
        shutil.copyfile(installer, work / INSTALLER)
        if file_hash(work / INSTALLER, "sha256") != SHA256:
            raise ValueError("Invalid Forge installer")
        java = Path(os.environ["JAVA_HOME"]) / "bin/java"
        subprocess.run([java, "-Xmx2G", "-jar", INSTALLER, "--installClient", game],
                       cwd=work, check=True, timeout=600)
        profile = game / "versions" / f"{MC}-forge-{FORGE}"
        if not (profile / (profile.name + ".json")).is_file():
            raise FileNotFoundError("No installed Forge profile")
        mods = profile / "mods"
        mods.mkdir(exist_ok=True)

        def fetch(line):
            sha, url = line.split()
            name = unquote(urlsplit(url).path.rsplit("/", 1)[-1])
            if Path(name).name != name or not name.endswith(".jar"):
                raise ValueError(f"Invalid artifact name {name}")
            path = mods / name
            with path.open("xb") as out:
                network.fetch(url, out, 64 * 1024**2, MOD_HOSTS)
            if file_hash(path, "sha256") != sha:
                raise ValueError(f"Unexpected digest for {name}")
            print("Verified", name, flush=True)

        with ThreadPoolExecutor(max_workers=4) as workers:
            list(workers.map(fetch, Path(__file__).with_name("mods.sha256").read_text().splitlines()))
        game.rename(home)

    pack = home / "versions" / profile.name
    print(f"MC_HOME={home}\nMC_PACK={pack}")
    if os.environ.get("GITHUB_ENV"):
        with open(os.environ["GITHUB_ENV"], "a", encoding="utf-8") as env:
            print(f"MC_HOME={home}\nMC_PACK={pack}", file=env)


if __name__ == "__main__":
    prepare()
