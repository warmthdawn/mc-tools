"""Isolated game directories. Only trusted, explicitly selected content is copied."""
from argparse import Namespace
from concurrent.futures import ThreadPoolExecutor
import base64
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import tempfile
import tomllib
import zipfile

from common import Problem, canonical, file_hash, instance, lock, require
from env import client, mods, setup_server, hostfiles
from common import declarations

PROJECT = Path(__file__).resolve().parents[2]
BUILD = PROJECT / "build"
EXTENSIONS = json.loads((PROJECT/"host/extensions/catalog.json").read_text())
CONTENT = ("mods", "config", "defaultconfigs", "datapacks", "resourcepacks", "shaderpacks",
           *(e["script"]["root"] for e in EXTENSIONS.values() if "script" in e))


def publish(stage, root):
    require(not root.exists() or (root.is_dir() and not any(root.iterdir())), "empty_directory_required")
    if not root.exists():
        stage.rename(root)
        return
    moved = []
    try:
        for path in stage.iterdir():
            target = root/path.name
            require(not target.exists() and not target.is_symlink(), "destination_changed")
            path.rename(target)
            moved.append(target)
    except BaseException:
        for target in reversed(moved):
            target.rename(stage/target.name)
        raise


def vanilla(stage, mc, *, asset_objects=True):
    spec = setup_server.version(mc)
    require(spec.get("arguments"), "modern_version_json_required")
    version = stage/"versions"/mc
    version.mkdir(parents=True)
    (version/(mc+".json")).write_bytes(canonical(spec))
    todo = {}
    def add(path, entry):
        require(stage in path.resolve().parents, "invalid_artifact_path")
        require(0 < entry["size"] <= 512*1024**2, "invalid_file_size")
        require(path not in todo or todo[path] == entry, "duplicate_artifact_path")
        todo[path] = entry
    add(version/(mc+".jar"), spec["downloads"]["client"])
    for lib in spec["libraries"]:
        if client.enabled(lib, {}):
            if lib.get("natives"):
                raise Problem("legacy_native_extraction_required")
            item = lib["downloads"]["artifact"]
            add(stage/"libraries"/item["path"], item)
    log = spec.get("logging",{}).get("client")
    if log:
        add(stage/"assets/log_configs"/client.segment(log["file"]["id"]), log["file"])
    index = spec["assetIndex"]
    from json import loads
    raw = setup_server.metadata(index["url"], digest=index["sha1"])
    dest = stage/"assets/indexes"/(client.segment(index["id"])+".json")
    dest.parent.mkdir(parents=True)
    dest.write_bytes(raw)
    # Data-only builds use the version index but never start the renderer.
    for asset in loads(raw)["objects"].values() if asset_objects else ():
        digest = asset["hash"]
        require(re.fullmatch("[a-f0-9]{40}", digest), "invalid_asset_hash")
        location = digest[:2] + "/" + digest
        add(stage/"assets/objects"/location, {"sha1":digest, "size":asset["size"],
            "url":"https://resources.download.minecraft.net/" + location})
    require(len(todo) <= 50000 and sum(e["size"] for e in todo.values()) <= 4*1024**3,
            "client_download_limit")
    def grab(pair):
        path, entry = pair
        obj = setup_server.artifact(entry["url"], "sha1", entry["sha1"], entry["size"])
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(obj, path)
        require(file_hash(path,"sha1") == entry["sha1"], "cache_changed")
    with ThreadPoolExecutor(max_workers=5) as pool:
        list(pool.map(grab, todo.items()))
    return {"version":mc, "minecraftVersion":mc, "assetsAndLibraries":len(todo)}


def copy_directory(src, dst):
    require(src.is_dir() and not src.is_symlink(), "missing_or_linked_content", path=str(src))
    def check(folder, names):
        for name in names:
            file = Path(folder) / name
            require(not file.is_symlink() and (file.is_file() or file.is_dir()),
                    "non_regular_content", path=str(file))
        return []
    shutil.copytree(src, dst, ignore=check)


def initialize(root, opts):
    require(not opts.copy or opts.source, "copy_requires_from")
    require(not opts.version or not opts.mc, "conflicting_versions")
    require(not root.exists() or (root.is_dir() and not any(root.iterdir())), "empty_directory_required")
    root.parent.mkdir(parents=True, exist_ok=True)
    with lock(root), tempfile.TemporaryDirectory(dir=root.parent, prefix=".mcenv-stage-") as tmp:
        stage = Path(tmp)/"client"
        stage.mkdir()
        if opts.mc:
            profile = vanilla(stage, opts.mc)
        else:
            src, shared, layers = client.profile_chain(Namespace(directory=opts.source or opts.root,
                                                               root=opts.root, version=opts.version))
            require(src != root and src not in root.parents, "separate_client_directory_required")
            vs, loaders = set(), {}
            for _, layer, _ in layers:
                versions, kinds = instance.declared(layer)
                vs.update(versions)
                loaders.update(kinds)
            require(len(vs) <= 1 and len(loaders) <= 1, "ambiguous_version")
            profile = {"root":str(shared), "version":layers[-1][0],
                       "minecraftVersion": next(iter(vs),None), "dependencies":loaders}
            for name in dict.fromkeys(opts.copy):
                require(re.fullmatch(r"[\w-]+", name) and name in CONTENT, "invalid_content_directory")
                copy_directory(src/name, stage/name)
        (stage/"mods").mkdir(exist_ok=True)
        (stage/".mcenv.json").write_bytes(canonical(profile))
        publish(stage,root)
    return {"directory":str(root), "copied":sorted(set(opts.copy)), **profile}


def host_files(root, target):
    files, issues = mods.scan(root, target)
    keys = {"mcbench", *("mcbench_"+k for k in EXTENSIONS)}
    found = {k: [] for k in keys}
    for name, desc in files.items():
        if desc["active"]:
            for key in keys.intersection(desc["ids"]):
                found[key].append(root/name)
    return files, found, issues


def unique_host(found):
    for key, paths in found.items():
        require(len(paths) < 2, "duplicate_mod_id", id=key, files=[p.name for p in paths])


HOST_BUILDS = {("forge", "1.20.1"): "mcbench.jar", ("neoforge", "1.21.1"): "mcbench-neoforge-1.21.1.jar"}


def host_loader_range(loader):
    # NeoForge's loaderVersion refers to FML. The NeoForge version itself is
    # constrained by a separate dependency. These sources ship in the ZIP.
    if loader == "forge":
        path = PROJECT / "host/resources/META-INF/mods.toml"
        return tomllib.loads(path.read_text(encoding="utf-8"))["loaderVersion"]
    path = PROJECT / "host/neoforge/resources/META-INF/neoforge.mods.toml"
    rules = tomllib.loads(path.read_text(encoding="utf-8"))["dependencies"]["mcbench"]
    return next(rule["versionRange"] for rule in rules if rule["modId"] == loader)


def extension_target(name, target, index, incomplete, supported):
    """Describe only the requested extension. The built JAR pins version-specific adapters."""
    spec = EXTENSIONS[name]
    path = BUILD/("mcbench-"+name+".jar")
    platform = {k:spec[k] for k in ("minecraft","loader","side")}
    suitable = (platform["minecraft"] == target["mc"] and platform["loader"] == target["loader"]
                and (platform["side"] == "BOTH" or platform["side"].lower() == target["side"]))
    requires = dict(spec["requires"])
    version = None
    if path.is_file():
        desc = declarations.read(path, {**target, "loader":spec["loader"], "side":"client"})
        version = desc["ids"].get("mcbench_"+name)
        require(version, "invalid_host_build", file=path.name)
        for rule in desc["rules"]:
            if rule["id"] in requires:
                requires[rule["id"]] = rule["spec"]
    mods = {}
    for key, constraint in requires.items():
        entries = index.get(key, [])
        rule = {"spec":constraint}
        status = declarations.dependency_status(rule,entries,incomplete=incomplete)
        mods[key] = {"requires":None if constraint=="installed" else constraint,
                     "found":[e["version"] for e in entries],
                     "status":"unknown" if constraint=="installed" or len(entries)>1 else status}
    return {**platform, "targetMatches":suitable and supported, "version":version, "mods":mods}


def host(root, opts):
    require(root.is_dir() and not (root/"mods").is_symlink(), "invalid_instance")
    require(all(name in EXTENSIONS and re.fullmatch(r"[a-z][a-z0-9_]*",name) for name in opts.extension),
            "unknown_extension")
    target = instance.inspect(root, partial=True)
    artifact = HOST_BUILDS.get((target["loader"],target["mc"]))
    constraint = host_loader_range(target["loader"]) if artifact else None
    supported = declarations.matches(target["loaderVersion"],constraint) if artifact else False
    available = [k for k,v in EXTENSIONS.items() if supported is not False and
                 target["loader"] == v["loader"] and target["mc"] == v["minecraft"]]
    sources = {"mcbench": BUILD/artifact} if artifact else {}
    sources.update({"mcbench_"+k:BUILD/("mcbench-"+k+".jar") for k in opts.extension if k in available})
    action = next((k for k in ("install","upgrade","rollback","uninstall") if getattr(opts,k,False)),None)
    if not action:
        managed = hostfiles.Installation(root,target)
        files, found, issues = host_files(root, target)
        index = declarations.dependency_index(files, target) if opts.extension else {}
        details = {k:extension_target(k,target,index,bool(issues),supported) for k in dict.fromkeys(opts.extension)}
        return {"directory":str(root), "installed":sorted({p.name for paths in found.values() for p in paths}),
                "target":target, "supported":supported, "loaderRange":constraint, "extensions":sorted(available), **managed.status(),
                **({"extensionTargets":details} if details else {}),
                "built":[str(p) for p in sources.values() if p.is_file()], "issues":issues}
    with lock(root):
        require(artifact and (supported is not False or action in ("uninstall","rollback")),
                "unsupported_host_target", target=target, loaderRange=constraint)
        require(not opts.extension or action in ("install","upgrade"), "unexpected_extension")
        managed = hostfiles.Installation(root,target)
        interrupted = "pending" in managed.state
        managed.check(recover=action=="rollback" and interrupted)
        result = {"directory":str(root), "action":action, "target":target,
                  "supported":supported, "loaderRange":constraint, "notices":[]}
        if interrupted:
            return {**result, **managed.recover()}
        if action=="upgrade":
            require(managed.current,"host_not_managed")
            for name in managed.current:
                if name!="mcbench.jar":
                    key=name[len("mcbench-"):-4]
                    require(key in available,"extension_target_mismatch", extension=key)
                    sources["mcbench_"+key]=BUILD/name
        require(set(opts.extension).issubset(available), "extension_target_mismatch", target=target, available=available)
        if target["side"] == "server":
            client_only = [f"mcbench-{k}.jar" for k in opts.extension if EXTENSIONS[k]["side"] == "CLIENT"]
            require(not client_only, "client_extension_on_server", files=client_only)
        files, found, _ = host_files(root, target)
        unique_host(found)
        active = {k:v for k,v in files.items() if v["active"]}
        wanted = dict(managed.current)
        touched = set()
        if action in ("rollback","uninstall"):
            if action=="rollback":
                require("previous" in managed.state,"no_host_rollback")
                wanted = managed.state["previous"]
            else:
                require(managed.current,"host_not_managed")
                wanted = {}
            sources = {name[:-4].replace("-","_"):managed.home/sha for name,sha in wanted.items()}
            removed = {name[:-4].replace("-","_") for name in managed.current.keys()-wanted.keys()}
            for name in managed.current:
                active.pop("mods/"+name,None)
            for path,desc in active.items():
                for rule in desc["rules"]:
                    require(rule["id"] not in removed or rule.get("breaks"), "host_dependency_in_use",
                            file=path, requires=rule["id"])
        for key, source in sources.items():
            require(source.is_file(), "host_build_required", file=str(source))
            desc = declarations.read(source, target)
            require(key in desc["ids"], "invalid_host_build", file=source.name)
            installed = found[key]
            dest = installed[0] if installed else root/"mods"/(key.replace("_","-")+".jar")
            sha = hostfiles.digest(source)
            actual = hostfiles.digest(dest)
            owned = dest.name in managed.current
            require(actual is None or actual==sha or owned and action in ("upgrade","rollback"),
                    "host_file_conflict", file=str(dest), id=key)
            if action=="rollback":
                require(wanted.get(dest.name)==sha and (owned or actual is None),
                        "host_file_conflict",file=str(dest),id=key)
            elif owned or actual is None:
                wanted[dest.name] = sha
                managed.save(source,sha)
            disabled = [k for k,v in files.items() if v["disabled"] and key in v["ids"]]
            require(installed or not disabled, "disabled_by_instance", id=key, files=disabled)
            path = "mods/"+dest.name
            touched.add(path)
            active[path] = {**desc, "active": True}
        missing, notices = [], []
        for status, _, info in declarations.affected_issues(active, target, touched):
            if status == "missing":
                missing.append(info["requires"])
            elif status == "unknown":
                notices.append({"code":"unverified_range", **info})
            else:
                raise Problem("version_constraint" if status == "mismatch" else "declared_incompatible", **info)
        require(not missing, "extension_dependencies_missing", missing=sorted(set(missing)),
                hint="Install enabled matching mods in this copy before installing extensions.")
        if sources and supported is None and not any(n["requires"]==target["loader"] for n in notices):
            notices.append({"code":"unverified_range", "requires":target["loader"],
                            "range":constraint, "found":[target["loaderVersion"]]})
        return {**result, **managed.commit(wanted), "notices":notices}


def project_plugins(root, opts, installed, target, files):
    plugins = opts.plugins
    require(plugins is True or isinstance(plugins, str) and plugins.strip(), "invalid_plugins_directory")
    path = root/".mcbench"/"plugins" if plugins is True else Path(plugins).absolute()
    require(path.parent != path and not path.is_symlink() and not path.parent.is_symlink() and
            (path.is_dir() or plugins is True and not path.exists()),
            "invalid_plugins_directory", path=str(path))
    require(not any(v.startswith(("-Dmcbench.plugins=", "-Dmcbench.node=", "-Dmcbench.runtime=",
                                  "-Dmcbench.startup=")) for v in opts.jvm), "duplicate_plugins_directory")
    node = shutil.which(os.environ.get("MCTOOLS_NODE") or "node")
    entry = PROJECT/"src/plugins/runtime.mjs"
    require(node and entry.is_file(), "plugin_runtime_missing", hint="Node.js >=24.12 and src/plugins/runtime.mjs")
    agent = BUILD/"mcbench-plugins.jar"
    try:
        with zipfile.ZipFile(installed) as host_jar:
            require("dev/mcbenchbridge/NodeWorker.class" in host_jar.namelist(),
                    "host_plugins_unavailable", path=str(installed))
        opts.jvm.extend(["-Dmcbench.plugins="+str(path), "-Dmcbench.node="+str(Path(node).absolute()),
                         "-Dmcbench.runtime="+str(entry)])
        if not getattr(opts, "startup_plugins", False):
            return
        with zipfile.ZipFile(agent) as jar:
            deps = jar.read("mcbench-libs.txt").decode("utf-8").splitlines()
    except (OSError, zipfile.BadZipFile, KeyError, UnicodeError) as exc:
        raise Problem("plugin_runtime_missing", path=str(agent), hint=host_repair_hint()) from exc
    for dep in deps:
        lib = BUILD/"deps"/dep
        require(lib.is_file(), "plugin_runtime_missing", path=str(lib), hint="node scripts/deps.mjs --fetch")
    opts.plugin_agent = "-javaagent:"+str(agent)
    # premain runs before ModList exists. Only use unambiguous active file declarations.
    found = {}
    for desc in files.values():
        if desc["active"]:
            for key, version in desc["ids"].items():
                found[key] = version if key not in found else None
    inventory = {"side":target["side"], "loader":target["loader"], "loaderVersion":target["loaderVersion"],
                 "minecraft":target["mc"], "mods":found}
    encoded = base64.b64encode(canonical(inventory)).decode("ascii")
    require(len(encoded) < 120000, "startup_inventory_too_large")
    opts.jvm.extend(["-Dmcbench.startup="+encoded, opts.plugin_agent])


def host_repair_hint():
    if (PROJECT/"release.json").is_file():
        return "node scripts/release.mjs --verify"
    return "node scripts/host.mjs --virtual"


def configure(root, opts):
    plugins = getattr(opts, "plugins", None)
    require(plugins is None or opts.bench, "plugins_require_bench")
    require(plugins is not None or not getattr(opts,"startup_plugins",False), "startup_requires_plugins")
    if getattr(opts,"virtual", False):
        require(opts.bench, "virtual_requires_bench")
        agent = BUILD/"mcbench-input.jar"
        for asset in (agent, BUILD/"mcbench-device.jar", BUILD/"deps"/"asm-9.7.1.jar"):
            require(asset.is_file(), "virtual_agent_build_required", path=str(asset),
                    hint="node scripts/deps.mjs --fetch" if asset.parent.name=="deps" else host_repair_hint())
        opts.jvm.append("-Dmcbench.virtual=true")
        opts.virtual_agent="-javaagent:"+str(agent)
        opts.jvm.append(opts.virtual_agent)
    if not opts.bench:
        return None
    require(os.name=="posix", "unix_socket_required")
    require(not (root/"mods").is_symlink(), "invalid_instance")
    target = instance.inspect(root, partial=True)
    files, found, _ = host_files(root, target)
    unique_host(found)
    require(found["mcbench"], "host_not_installed", hint="mcenv host --install")
    if plugins is not None:
        project_plugins(root, opts, found["mcbench"][0], target, files)
    require(not any(v.startswith("-Dmcbench.dir=") for v in opts.jvm), "duplicate_host_directory")
    # The Host atomically creates this private directory. Keep UNIX socket paths short on macOS.
    path = "/tmp/mcb-" + secrets.token_hex(16)
    opts.jvm.append("-Dmcbench.dir="+path)
    return path
