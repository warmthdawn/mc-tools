"""Fetch exact server artifacts from their official hosts and stage loader installations."""

from __future__ import annotations

import io
import json
import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path
from urllib.parse import urlsplit

from env import dedicated
from common import lock
from common import instance
from env import jvm
from common import network
from get import packs
from common import (
    Problem,
    atomic,
    cache_root,
    file_hash,
    fingerprint,
    label_id,
    require,
)

MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
HOSTS = {
    "piston-meta.mojang.com",
    "libraries.minecraft.net",
    "resources.download.minecraft.net",
    "piston-data.mojang.com",
    "launcher.mojang.com",
    "launchermeta.mojang.com",
    "maven.minecraftforge.net",
    "maven.neoforged.net",
    "maven.fabricmc.net",
    "meta.fabricmc.net",
}


def metadata(url, fresh=False, digest=None):
    network.valid_url(url, HOSTS)
    path = cache_root() / "runtime" / (fingerprint(url) + ".meta")
    if not path.is_file() or fresh or (digest and file_hash(path, "sha1") != digest):
        stream = io.BytesIO()
        network.fetch(url, stream, 8 * 1024 * 1024, HOSTS)
        raw = stream.getvalue()
        if digest:
            import hashlib

            require(hashlib.sha1(raw).hexdigest() == digest, "metadata_hash_mismatch")
        atomic(path, raw)
    return path.read_bytes()


def version(mc):
    label_id(mc)
    manifest = json.loads(metadata(MANIFEST))
    match = next((v for v in manifest["versions"] if v["id"] == mc), None)
    if not match and not network.OFFLINE:
        manifest = json.loads(metadata(MANIFEST, True))
        match = next((v for v in manifest["versions"] if v["id"] == mc), None)
    require(match, "minecraft_version_not_found", mc=mc)
    require(
        urlsplit(match["url"]).netloc in {"piston-meta.mojang.com", "launchermeta.mojang.com"},
        "invalid_version_source",
    )
    spec = json.loads(metadata(match["url"], digest=match["sha1"]))
    require(spec["id"] == mc, "version_metadata_mismatch")
    return spec


def artifact(url, algo, digest, size=None):
    network.valid_url(url, HOSTS)
    require(
        re.fullmatch(r"[0-9a-f]+", digest) and len(digest) == {"sha1": 40, "sha256": 64}[algo],
        "invalid_artifact_hash",
    )
    path = cache_root() / "runtime" / algo / digest
    if path.is_file() and file_hash(path, algo) == digest:
        return path
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as stream:
            network.fetch(url, stream, size or 96 * 1024 * 1024, HOSTS)
        require(
            (size is None or Path(tmp).stat().st_size == size) and file_hash(Path(tmp), algo) == digest,
            "integrity_mismatch",
            file=urlsplit(url).path.split("/")[-1],
        )
        os.replace(tmp, path)
    finally:
        Path(tmp).unlink(missing_ok=True)
    return path


def vanilla(spec, root):
    server = spec["downloads"].get("server")
    require(server, "server_download_unavailable", mc=spec["id"])
    dest = root / "server.jar"
    if root.is_dir() and instance.server_layout(root):
        entry, _ = dedicated.entry(root)
        require(entry["loader"] == "vanilla", "server_install_target_mismatch", found=entry)
    require(not dest.is_symlink(), "symlink_server_jar")
    if dest.exists():
        require(dest.is_file() and file_hash(dest, "sha1") == server["sha1"], "server_jar_conflict")
        return {"changed": False, "entry": "server.jar", "sha1": server["sha1"]}
    require(not root.exists() or not any(root.iterdir()), "server_install_needs_empty_directory")
    require(
        urlsplit(server["url"]).netloc in {"piston-data.mojang.com", "launcher.mojang.com"},
        "invalid_mojang_download",
    )
    src = artifact(server["url"], "sha1", server["sha1"], server["size"])
    root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=root, prefix=".mcenv-") as work:
        staged = Path(work) / "server.jar"
        shutil.copyfile(src, staged)
        require(file_hash(staged, "sha1") == server["sha1"], "cache_changed")
        os.link(staged, dest)
    return {"changed": True, "entry": "server.jar", "sha1": server["sha1"]}


def installer(loader, mc, rev):
    if loader == "forge":
        tag = mc + "-" + rev
        url = (
            "https://maven.minecraftforge.net/net/minecraftforge/forge/"
            + tag
            + "/forge-"
            + tag
            + "-installer.jar"
        )
        algo = "sha1"
    elif loader == "neoforge":
        url = (
            "https://maven.neoforged.net/releases/net/neoforged/neoforge/"
            + rev
            + "/neoforge-"
            + rev
            + "-installer.jar"
        )
        algo = "sha256"
    else:
        rows = json.loads(metadata("https://meta.fabricmc.net/v2/versions/installer"))
        tag = next((label_id(row["version"]) for row in rows if row.get("stable")), None)
        require(tag, "installer_version_unavailable", loader=loader)
        url = (
            "https://maven.fabricmc.net/net/fabricmc/fabric-installer/"
            + tag
            + "/fabric-installer-"
            + tag
            + ".jar"
        )
        algo = "sha1"
    digest = metadata(url + "." + algo).decode("ascii").strip().split()[0].lower()
    return artifact(url, algo, digest), {algo: digest, "source": url}


def check_install(root, spec, loader, rev):
    meta, _ = dedicated.entry(root)
    require(
        meta.get("mc") == spec["id"]
        and meta.get("loader") == loader
        and meta.get("loaderVersion") == rev,
        "server_install_target_mismatch",
        found=meta,
        requested={"mc": spec["id"], "loader": loader, "loaderVersion": rev},
    )
    upstream = dedicated.mojang_jar(root, meta)
    sha1 = spec["downloads"]["server"]["sha1"]
    require(re.fullmatch("[0-9a-f]{40}", sha1), "invalid_artifact_hash")
    require(file_hash(upstream, "sha1") == sha1, "server_jar_conflict", file=upstream.name)
    # Also reuse the loader's verified Mojang download for subsequent offline installs.
    cached = cache_root() / "runtime" / "sha1" / sha1
    if not cached.is_file():
        cached.parent.mkdir(parents=True, mode=0o700, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=cached.parent) as tmp:
            copy = Path(tmp) / "server.jar"
            shutil.copyfile(upstream, copy)
            require(file_hash(copy, "sha1") == sha1, "server_jar_conflict", file=upstream.name)
            os.replace(copy, cached)
    return {"entry": meta["entry"], "sha1": sha1}


def installer_failure(loader, code, lines):
    # Java stack frames frequently fill the tail and hide the actionable cause.
    reasons = [s.strip() for s in lines if re.search(r"(?i)exception|caused by:|error:|failed to", s)]
    kind = "installer_failed"
    if any("SocketTimeoutException" in s for s in reasons):
        kind = "network_timeout"
    elif any(
        re.search(r"UnknownHostException|ConnectException|NoRouteToHostException", s) for s in reasons
    ):
        kind = "network_unavailable"
    raise Problem(
        kind,
        stage="installer",
        loader=loader,
        exitCode=code,
        diagnostic={"console": jvm.redact("\n".join(lines))},
    )


def modded(spec, root, loader, rev, java):
    if root.exists() and any(root.iterdir()):
        require(instance.server_layout(root), "server_install_needs_empty_directory")
        return {"changed": False, **check_install(root, spec, loader, rev)}
    require(not network.OFFLINE, "installer_requires_network", loader=loader)
    mc = spec["id"]
    selected = jvm.select(spec["javaVersion"]["majorVersion"], java)
    require(
        not selected["major"] or selected["major"] >= selected["requested"],
        "java_too_old",
        java=selected,
    )
    binary, source = installer(loader, mc, rev)
    root.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=root.parent, prefix=".mcenv-install-") as work:
        stage = Path(work) / "server"
        stage.mkdir()
        # Some installers put a log alongside their own JAR.
        local = Path(work) / "installer.jar"
        shutil.copyfile(binary, local)
        algo = "sha256" if "sha256" in source else "sha1"
        require(file_hash(local, algo) == source[algo], "cache_changed")
        command = [selected["executable"], "-Djava.awt.headless=true", "-jar", str(local)]
        if loader == "fabric":
            command.extend(
                ["server", "-mcversion", mc, "-loader", rev, "-downloadMinecraft", "-dir", str(stage)]
            )
        else:
            command.append("--installServer")
        try:
            with (Path(work) / "setup.log").open("w+b") as stream:
                result = subprocess.run(
                    command,
                    stdin=subprocess.DEVNULL,
                    stdout=stream,
                    stderr=subprocess.STDOUT,
                    cwd=stage,
                    timeout=900,
                    env=jvm.clean_env(),
                )
                if result.returncode:
                    stream.seek(0)
                    installer_failure(
                        loader, result.returncode, stream.read().decode(errors="replace").splitlines()
                    )
        except subprocess.TimeoutExpired:
            raise Problem("installer_timeout", loader=loader,
                          diagnostic={"console": jvm.redact((Path(work)/"setup.log").read_text(errors="replace"))}) from None
        checked = check_install(stage, spec, loader, rev)
        require(not root.exists() or not any(root.iterdir()), "server_install_target_changed")
        if root.exists():
            # Publish staged entries only; never replace an existing game root.
            moved = []
            try:
                for item in stage.iterdir():
                    target = root / item.name
                    require(
                        not target.exists() and not target.is_symlink(), "server_install_target_changed"
                    )
                    item.rename(target)
                    moved.append(target)
            except BaseException:
                for item in reversed(moved):
                    item.rename(stage / item.name)
                raise
        else:
            stage.rename(root)
    return {"changed": True, **checked, "installer": source, "java": selected}


def install_server(root, opts):
    require(not root.exists() or root.is_dir(), "invalid_directory")
    mc, loader, rev = opts.mc, opts.loader, opts.loader_version
    if opts.source and (opts.source.startswith("https://") or Path(opts.source).expanduser().is_file()):
        _, manifest = packs.reference(opts.source)
        versions, loaders = instance.declared(manifest)
        require(
            len(versions) == 1 and len(loaders) <= 1,
            "ambiguous_pack_target",
            minecraft=versions,
            loaders=loaders,
        )
        require(
            (not mc or mc == versions[0]) and (not loaders or not loader or loader in loaders),
            "target_mismatch",
            minecraft=versions,
            loaders=loaders,
        )
        mc = versions[0]
        if loaders:
            loader, declared = next(iter(loaders.items()))
            require(
                not rev or not declared or rev == declared, "loader_version_mismatch", declared=declared
            )
            rev = declared or rev
    elif opts.source:
        origin = instance.directory(opts.source)
        require(
            root != origin and origin not in root.parents and root not in origin.parents,
            "separate_server_directory_required",
        )
        profile = instance.inspect(
            origin, mc, loader if loader != "vanilla" else None, partial=True, loader_version=rev
        )
        require(loader != "vanilla" or not profile["loader"], "target_mismatch")
        mc, loader, rev = profile["mc"], profile["loader"] or loader, profile["loaderVersion"]
    loader = loader or "vanilla"
    require(
        loader in ("vanilla", "forge", "neoforge", "fabric"),
        "unsupported_server_installer",
        loader=loader,
    )
    require(mc, "minecraft_version_required", hint="--mc VERSION or --from CLIENT")
    require(
        (loader == "vanilla") == (not rev),
        "loader_version_required" if loader != "vanilla" else "unexpected_loader_version",
    )
    if rev:
        label_id(rev)
    with lock(root):
        spec = version(mc)
        result = (
            vanilla(spec, root) if loader == "vanilla" else modded(spec, root, loader, rev, opts.java)
        )
    return {
        "directory": str(root),
        "mc": mc,
        "loader": loader,
        "loaderVersion": rev,
        **result,
        "worldStarted": False,
    }
