"""Discover native Java server entries without executing pack-supplied shell scripts."""

from __future__ import annotations

import json
import os
import re
import zipfile

from common import Problem, require

FML = ("libraries/net/minecraftforge/forge", "libraries/net/neoforged/neoforge")
ARGFILE = "win_args.txt" if os.name == "nt" else "unix_args.txt"


def regular(root, path):
    require(
        not path.is_symlink() and root in path.resolve().parents and path.is_file(),
        "invalid_server_file",
        file=str(path),
    )
    return path


def read_argfile(path):
    """Read the quoting, comments and in-quote escapes used by Java @files."""
    require(path.stat().st_size <= 2 * 1024 * 1024, "argument_file_too_large", file=path.name)
    text = path.read_text(encoding="utf-8-sig")
    result, token, quote = [], [], None
    i = 0
    while i < len(text):
        c = text[i]
        i += 1
        if quote:
            if c == quote:
                quote = None
            elif c == "\\" and i < len(text):
                char = text[i]
                i += 1
                if char == "\n":
                    while i < len(text) and text[i] in " \t":
                        i += 1
                else:
                    token.append({"n": "\n", "t": "\t", "r": "\r", "f": "\f"}.get(char, char))
            else:
                token.append(c)
        elif c in ('"', "'"):
            quote = c
        elif c.isspace() or c == "#":
            if token:
                result.append("".join(token))
                token = []
            if c == "#":
                while i < len(text) and text[i] != "\n":
                    i += 1
        else:
            token.append(c)
    require(not quote, "unterminated_jvm_quote", file=path.name)
    if token:
        result.append("".join(token))
    return result


def jar_metadata(path):
    try:
        with zipfile.ZipFile(path) as z:
            info = {}
            if "version.json" in z.namelist() and z.getinfo("version.json").file_size < 256000:
                version = json.loads(z.read("version.json"))
                info = {"mc": version.get("id"), "requested": version.get("java_version")}
            if (
                "META-INF/MANIFEST.MF" in z.namelist()
                and z.getinfo("META-INF/MANIFEST.MF").file_size < 256000
            ):
                manifest = z.read("META-INF/MANIFEST.MF").decode(errors="replace")
                main = re.search(r"(?im)^Main-Class:\s*(\S+)", manifest)
                if main:
                    info["mainClass"] = main[1]
            return info
    except (zipfile.BadZipFile, ValueError, RuntimeError):
        raise Problem("invalid_server_jar", file=path.name) from None


def option(args, name):
    if name in args and args.index(name) + 1 < len(args):
        return args[args.index(name) + 1]
    return next((a.partition("=")[2] for a in args if a.startswith(name + "=")), None)


def entry(root, jar=None, argfile=None):
    require(not (jar and argfile), "conflicting_server_entries")
    if not jar:
        files = (
            [root / argfile]
            if argfile
            else sorted(p for d in FML for p in (root / d).glob("*/" + ARGFILE))
        )
        if len(files) > 1:
            script = root / ("run.bat" if os.name == "nt" else "run.sh")
            if script.is_file() and not script.is_symlink() and script.stat().st_size < 1024 * 1024:
                lines = script.read_text(errors="replace").replace("\\", "/").splitlines()
                references = [
                    p
                    for p in files
                    if any(
                        "@" + p.relative_to(root).as_posix() in s
                        for s in lines
                        if not s.strip().lower().startswith(("#", "rem ", "::"))
                    )
                ]
                if len(references) == 1:
                    files = references
        require(
            len(files) < 2,
            "ambiguous_server_entry",
            choices=[str(p.relative_to(root)) for p in files[:10]],
            hint="--args-file",
        )
        if files:
            path = regular(root, files[0]).resolve()
            args = read_argfile(path)
            mc = option(args, "--fml.mcVersion")
            loader = (
                "neoforge"
                if "neoforge" in path.parts or option(args, "--fml.neoForgeVersion")
                else "forge"
            )
            revision = (
                option(args, "--fml.neoForgeVersion")
                or option(args, "--fml.forgeVersion")
                or path.parent.name
            )
            launch = option(args, "--launchTarget")
            require(launch and "server" in launch.lower(), "not_server_args", file=str(path))
            meta = {
                "entry": path.relative_to(root).as_posix(),
                "loader": loader,
                "loaderVersion": revision,
                "mc": mc,
                "launchTarget": launch,
            }
            if mc and re.fullmatch(r"[\w.+-]+", mc):
                upstream = (
                    root / "libraries" / "net" / "minecraft" / "server" / mc / ("server-" + mc + ".jar")
                )
                if upstream.is_file() and root in upstream.resolve().parents:
                    meta["requested"] = jar_metadata(upstream).get("requested")
            return meta, args
    names = [jar] if jar else ["fabric-server-launch.jar", "quilt-server-launch.jar"]
    paths = [root / name for name in names if (root / name).is_file()]
    if not jar and not paths and (root / "server.jar").is_file():
        paths = [root / "server.jar"]
    if not jar and not paths:
        paths = sorted(
            p
            for p in root.glob("*.jar")
            if p.name.startswith(
                (
                    "fabric-server-mc.",
                    "minecraft_server.",
                    "paper-",
                    "purpur-",
                    "spigot-",
                    "quilt-server-",
                )
            )
        )
    require(paths, "server_entry_not_found", hint="--jar FILE or --args-file FILE")
    require(
        len(paths) == 1,
        "ambiguous_server_entry",
        choices=[p.name for p in paths[:10]],
        hint="--jar FILE",
    )
    file = regular(root, paths[0]).resolve()
    meta = jar_metadata(file)
    require(meta.get("mainClass"), "server_main_missing", file=file.name)
    loader = (
        "vanilla"
        if meta["mainClass"] in ("net.minecraft.bundler.Main", "net.minecraft.server.Main")
        else "jar"
    )
    for family in ("fabric", "quilt", "paper", "purpur"):
        if family in meta["mainClass"].lower() or file.name.lower().startswith(family + "-"):
            loader = family
    rel = file.relative_to(root).as_posix()
    if loader in ("fabric", "quilt") and (root / "server.jar").is_file() and rel != "server.jar":
        vanilla = jar_metadata(regular(root, root / "server.jar"))
        meta.update({k: v for k, v in vanilla.items() if k in ("mc", "requested")})
        versions = sorted(
            (
                root / "libraries" / "net" / loader.replace("fabric", "fabricmc") / (loader + "-loader")
            ).glob("*")
        )
        if len(versions) == 1:
            meta["loaderVersion"] = versions[0].name
    return {**meta, "entry": rel, "loader": loader}, ["-jar", rel]
