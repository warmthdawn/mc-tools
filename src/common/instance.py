"""Identify a game directory and read the launcher / pack version declarations."""

from __future__ import annotations

import json
import re
import zipfile
from pathlib import Path

from common import (
    KINDS,
    LOADERS,
    MAX_MANIFEST,
    Problem,
    cache_root,
    file_hash,
    read_json,
    require,
)


def archive(path):
    if path.is_dir():
        path = next(
            (path / n for n in ("modrinth.index.json", "manifest.json") if (path / n).is_file()), path
        )
    require(path.is_file(), "pack_manifest_not_found", path=str(path))
    if path.suffix == ".json":
        obj = read_json(path)
    else:
        try:
            with zipfile.ZipFile(path) as z:
                indexes = [
                    i for i in z.infolist() if i.filename in ("modrinth.index.json", "manifest.json")
                ]
                require(len(indexes) == 1, "ambiguous_or_missing_pack_manifest")
                require(indexes[0].file_size <= MAX_MANIFEST, "metadata_too_large")
                obj = json.loads(z.read(indexes[0]))
        except (zipfile.BadZipFile, ValueError, RuntimeError, RecursionError):
            raise Problem("invalid_pack_archive", file=str(path)) from None
    require(isinstance(obj, dict) and isinstance(obj.get("files"), list), "invalid_pack_manifest")
    if obj.get("game") == "minecraft" and obj.get("formatVersion") == 1:
        return "mr", obj
    if obj.get("manifestType") == "minecraftModpack" and obj.get("manifestVersion") == 1:
        return "cf", obj
    raise Problem("unsupported_pack_manifest")


def declared(data):
    mc, loaders = set(), {}

    def add_loader(key, value=None):
        name = {
            "fabric-loader": "fabric",
            "quilt-loader": "quilt",
            "net.minecraftforge": "forge",
            "net.neoforged": "neoforge",
            "net.fabricmc.fabric-loader": "fabric",
            "org.quiltmc.quilt-loader": "quilt",
        }.get(key, key)
        if name in LOADERS:
            loaders[name] = value or loaders.get(name)

    def add_mc(value):
        if isinstance(value, str) and value:
            mc.add(value)

    deps = data.get("dependencies", {})
    if isinstance(deps, dict):
        add_mc(deps.get("minecraft"))
        for key, value in deps.items():
            add_loader(key, value)
    if isinstance(data.get("minecraft"), dict):
        spec = data["minecraft"]
        add_mc(spec.get("version"))
        versions = spec.get("modLoaders", [])
        for loader in [v for v in versions if v.get("primary")] or versions:
            key, _, value = loader.get("id", "").partition("-")
            add_loader(key, value)
    for component in data.get("components", []):
        if component.get("uid") == "net.minecraft":
            add_mc(component.get("version"))
        else:
            add_loader(component.get("uid"), component.get("version"))
    add_mc(data.get("inheritsFrom"))
    add_mc(data.get("gameVersion"))
    add_mc(data.get("minecraftVersion"))
    base = data.get("baseModLoader") or {}
    if isinstance(base, dict):
        add_mc(base.get("minecraftVersion"))
        key, _, number = base.get("name", "").partition("-")
        add_loader(key, number)
    for lib in data.get("libraries", []):
        parts = lib.get("name", "").split(":")
        if len(parts) < 3:
            continue
        group, name, value = parts[:3]
        if name in ("fabric-loader", "quilt-loader", "neoforge"):
            add_loader(name, value)
        if group == "net.minecraftforge" and name in ("fmlloader", "forge"):
            game, sep, version = value.partition("-")
            if sep:
                add_mc(game)
            add_loader("forge", version or value)
        if (group, name) in (("net.fabricmc", "intermediary"), ("net.minecraft", "client")):
            add_mc(value)
    args = data.get("arguments", {}).get("game", [])
    for key, name in (
        ("--fml.mcVersion", "minecraft"),
        ("--fml.forgeVersion", "forge"),
        ("--fml.neoForgeVersion", "neoforge"),
    ):
        if key in args and args.index(key) + 1 < len(args):
            value = args[args.index(key) + 1]
            if name == "minecraft":
                add_mc(value)
            elif name != "forge" or "neoforge" not in loaders:
                add_loader(name, value)
    if not mc and re.fullmatch(r"\d+\.\d+(?:\.\d+)?", data.get("id", "")):
        add_mc(data["id"])
    return sorted(mc), loaders


def server_layout(path):
    if any(
        (path / name).is_file()
        for name in ("server.jar", "fabric-server-launch.jar", "quilt-server-launch.jar")
    ):
        return True
    from common.server import ARGFILE, FML

    return any(any((path / d).glob("*/" + ARGFILE)) for d in FML)


def directory(value):
    path = Path(value).expanduser().resolve()
    require(path.is_dir(), "instance_not_found", path=str(path))
    if path.name == "mods":
        path = path.parent
    if (path / "mmc-pack.json").is_file() and not (path / "mods").exists():
        options = [path / n for n in (".minecraft", "minecraft") if (path / n).is_dir()]
        require(len(options) <= 1, "ambiguous_instance", paths=list(map(str, options)))
        if options:
            require(not options[0].is_symlink(), "symlink_instance")
            path = options[0]
    require(not (path / "mods").is_symlink(), "symlink_mods")
    require(not (path / "mods").exists() or (path / "mods").is_dir(), "invalid_mods_directory")
    require(
        not (path / "versions").is_dir() or (path / "mods").is_dir() or server_layout(path),
        "choose_game_directory",
        hint="Pass the instance directory, not a shared launcher root.",
    )
    return path


def inspect(
    root, mc=None, loader=None, side=None, reference=None, *, partial=False, loader_version=None
):
    files = [
        root / n
        for n in (
            "modrinth.index.json",
            "manifest.json",
            "mmc-pack.json",
            "minecraftinstance.json",
            ".mcenv.json",
            root.name + ".json",
        )
    ]
    if root.name in (".minecraft", "minecraft"):
        files.append(root.parent / "mmc-pack.json")
    facts, versions, loaders = [], set(), set()

    def learn(src, data):
        if not isinstance(data, dict):
            return
        vs, ls = declared(data)
        if vs or ls:
            versions.update(vs)
            loaders.update(ls)
            facts.append({"source": src, "minecraft": vs, "loaders": ls})

    for path in files:
        if path.is_file() and not path.is_symlink():
            learn(
                str(path.relative_to(root)) if root in path.parents else "../mmc-pack.json",
                read_json(path),
            )
    if server_layout(root) and side != "client":
        from common.server import entry

        info, _ = entry(root)
        side = "server"
        kind = info.get("loader")
        if kind == "vanilla" and not partial:
            raise Problem("vanilla_server_has_no_mod_loader", mc=info.get("mc"))
        learn(
            info["entry"],
            {
                "minecraftVersion": info.get("mc"),
                "dependencies": {kind: info.get("loaderVersion")} if kind in LOADERS else {},
            },
        )
    side = side or "client"
    if reference:
        learn("--from", reference)
    if mc:
        versions.add(mc)
    if loader:
        loaders.add(loader)
    require(
        len(versions) <= 1 and len(loaders) <= 1,
        "target_mismatch",
        minecraft=sorted(versions),
        loaders=sorted(loaders),
        evidence=facts,
    )
    if not partial:
        require(
            versions and loaders,
            "target_required",
            missing=[n for n, v in (("--mc", versions), ("--loader", loaders)) if not v],
            evidence=facts,
        )
    version, kind = next(iter(versions), None), next(iter(loaders), None)
    if version:
        require(re.fullmatch(r"[A-Za-z0-9_.+-]{1,64}", version), "invalid_minecraft_version")
    revisions = {
        str(f["loaders"][kind]) for f in facts if f["source"] != "--from" and f["loaders"].get(kind)
    }
    if loader_version:
        require(
            kind and re.fullmatch(r"[A-Za-z0-9_.+-]{1,64}", loader_version), "invalid_loader_version"
        )
        revisions.add(loader_version)
    require(len(revisions) <= 1, "loader_version_mismatch", versions=sorted(revisions), evidence=facts)
    if not revisions:
        revisions = {str(f["loaders"][kind]) for f in facts if f["loaders"].get(kind)}
    return {
        "mc": version,
        "loader": kind,
        "loaderVersion": next(iter(revisions), None),
        "side": side,
        "evidence": facts,
    }


def snapshot(root):
    """Anchor the plan to the actual mod set, including intentionally disabled files."""
    files = {}
    for name, ext in KINDS.items():
        folder = root / name
        require(not folder.is_symlink(), "symlink_directory", directory=name)
        if not folder.is_dir():
            require(not folder.exists(), "invalid_directory", directory=name)
            continue
        for f in sorted(folder.iterdir()):
            if not f.name.lower().endswith((ext, ext + ".disabled")):
                continue
            require(f.is_file() and not f.is_symlink(), "non_regular_mod", file=f.name)
            files[name + "/" + f.name] = file_hash(f)
    return files


def outside_instance(root):
    cache = cache_root()
    require(
        root != cache and root not in cache.parents,
        "cache_inside_instance",
        hint="Set MCTOOLS_CACHE outside the instance.",
    )
