"""Plan modern Java Edition clients using their installed launcher-format version metadata."""

from __future__ import annotations

import json
import os
import platform
import re
import subprocess
import sys
from pathlib import Path

from common import instance
from env import jvm
from env import properties
from common import Problem, read_json, require

OS_NAME = {"Darwin": "osx", "Linux": "linux", "Windows": "windows"}.get(
    platform.system(), platform.system().lower()
)
SESSION_KEYS = {
    "auth_player_name": "name",
    "auth_uuid": "uuid",
    "auth_access_token": "accessToken",
    "clientid": "clientId",
    "auth_xuid": "xuid",
}
PROTECTED = {
    "--uuid",
    "--username",
    "--accessToken",
    "--clientId",
    "--xuid",
    "--gameDir",
    "--assetsDir",
    "--assetIndex",
    "--version",
    "--userType",
    "--userProperties",
    "--launchTarget",
    "--server",
    "--port",
    "--width",
    "--height",
    "--quickPlayPath",
    "--quickPlayRealms",
    "--quickPlayMultiplayer",
    "--quickPlaySingleplayer",
}


def segment(name):
    require(
        isinstance(name, str)
        and name.strip() not in ("", ".", "..")
        and not re.search(r"[/\\:\x00-\x1f]", name),
        "invalid_profile_identifier",
    )
    return name


def profile_chain(opts):
    game = Path(opts.directory).expanduser().resolve()
    require(game.is_dir(), "instance_not_found", directory=str(game))
    if not opts.root and not opts.version and (game / ".mcenv.json").is_file():
        profile = read_json(game / ".mcenv.json")
        opts.root = profile.get("root") or str(game)
        opts.version = profile["version"]
    isolated = game.parent.name == "versions"
    shared = (
        Path(opts.root).expanduser().resolve()
        if opts.root
        else game.parent.parent
        if isolated
        else game
    )
    selected = opts.version or (
        game.name if isolated or (game / (game.name + ".json")).is_file() else None
    )
    if not selected:
        candidates = sorted(
            p.name for p in (shared / "versions").glob("*") if (p / (p.name + ".json")).is_file()
        )
        require(
            len(candidates) == 1,
            "choose_version",
            choices=candidates[:20],
            hint="--version ID, --root SHARED_DIR",
        )
        selected = candidates[0]
    layers = []
    seen = set()
    current = selected
    while current:
        segment(current)
        require(
            current not in seen and len(layers) < 16, "invalid_version_inheritance", profile=current
        )
        seen.add(current)
        folder = shared / "versions" / current
        if current == game.name and (game / (current + ".json")).is_file():
            folder = game
        file = folder / (current + ".json")
        require(file.is_file(), "version_profile_not_found", path=str(file))
        doc = read_json(file)
        layers.append((current, doc, folder))
        current = doc.get("inheritsFrom")
    return game, shared, list(reversed(layers))


def enabled(item, features):
    if "rules" not in item:
        return True
    answer = False
    for rule in item["rules"]:
        osrule = rule.get("os", {})
        if osrule.get("name", OS_NAME) != OS_NAME:
            continue
        arch = platform.machine().lower()
        names = {
            "arm64": {"aarch64", "arm64"},
            "aarch64": {"aarch64", "arm64"},
            "amd64": {"amd64", "x86_64"},
            "x86_64": {"amd64", "x86_64"},
        }
        if "arch" in osrule and osrule["arch"].lower() not in names.get(arch, {arch}):
            continue
        if osrule.get("version"):
            try:
                if not re.search(
                    osrule["version"],
                    platform.version() if OS_NAME == "windows" else platform.release(),
                ):
                    continue
            except re.error:
                raise Problem("invalid_os_rule") from None
        if all(features.get(k, False) == v for k, v in rule.get("features", {}).items()):
            answer = rule.get("action") == "allow"
    return answer


def expand_entries(items, features):
    for item in items:
        if isinstance(item, str):
            yield item
        elif enabled(item, features):
            values = item["value"]
            yield from values if isinstance(values, list) else [values]


def library(lib, root):
    coords, _, extension = lib["name"].partition("@")
    parts = coords.split(":")
    require(len(parts) in (3, 4), "invalid_library_coordinate")
    group, name, version = parts[:3]
    classifier = parts[3] if len(parts) == 4 else ""
    key = (group, name, classifier, extension or "jar")
    filename = "-".join(parts[1:]) + "." + (extension or "jar")
    artifact = lib.get("downloads", {}).get("artifact")
    path = (artifact or {}).get("path") or "/".join((group.replace(".", "/"), name, version, filename))
    require(
        not Path(path).is_absolute()
        and ".." not in re.split(r"[/\\]", path)
        and not re.search(r"[\x00-\x1f:]", path),
        "invalid_library_path",
    )
    return key, root / "libraries" / path


def substitute(item, mapping):
    def replace(m):
        require(m[1] in mapping, "unknown_launch_placeholder", key=m[1])
        return str(mapping[m[1]])

    result = re.sub(r"\$\{([^}]+)\}", replace, item)
    require(not re.search(r"[\x00\r\n]", result), "invalid_argument")
    return result


def destination(opts):
    if opts.world:
        return properties.world_name(opts.world)
    if opts.join:
        m = re.fullmatch(r"(\[[0-9A-Fa-f:.]+\]|[\w.-]+)(?::(\d{1,5}))?", opts.join)
        require(m and (not m[2] or 1 <= int(m[2]) <= 65535), "invalid_server_address")
        return opts.join
    return None


def local_server(directory, client_mc, running, run_id=None):
    from env import dedicated
    from env import supervisor

    root = Path(directory).expanduser().resolve()
    require(root.is_dir(), "server_directory_not_found", directory=str(root))
    state = supervisor.snapshot(supervisor.directory(root), run_id)
    active = state["status"] in ("starting", "ready", "stopping")
    require(not run_id or active, "server_not_ready", runId=run_id, status=state["status"])
    entry = state.get("server") if active else None
    if not entry:
        entry, _ = dedicated.entry(root)
    mc = entry.get("mc")
    require(
        not client_mc or not mc or client_mc == mc,
        "client_server_version_mismatch",
        client=client_mc,
        server=mc,
    )
    if active:
        settings = state["settings"]
        port = settings["port"]
        host = settings["bind"]
        source = "run"
        if running:
            require(state["status"] == "ready", "server_not_ready", runId=state["runId"])
    else:
        cfg = properties.values(root / "server.properties")
        raw_port = cfg.get("server-port", "25565")
        properties.validate("server-port", raw_port)
        port = int(raw_port)
        host = cfg.get("server-ip", "")
        source = "server.properties" if cfg else "default"
    if host in ("", "*", "0.0.0.0"):
        host = "127.0.0.1"
    elif host == "::":
        host = "[::1]"
    elif ":" in host and not host.startswith("["):
        host = "[" + host + "]"
    return {
        "endpoint": host + ":" + str(port),
        "source": source,
        "status": state["status"],
        "runId": state.get("runId") if active else None,
        "mc": mc,
        "loader": entry.get("loader"),
        "loaderVersion": entry.get("loaderVersion"),
    }


def build(opts, chain):
    game, root, layers = chain
    selected, _, folder = layers[-1]
    base = layers[0][1]
    settings = {}
    for _, doc, _ in layers:
        settings.update(doc)
    klass = settings.get("mainClass", "")
    require(re.fullmatch(r"[\w.$]+", klass), "invalid_main_class")
    require(base.get("arguments", {}).get("game"), "modern_version_json_required")
    vs, loaders = instance.declared(base)
    mc = vs[0] if len(vs) == 1 else None
    for _, doc, _ in layers[1:]:
        loaders.update(instance.declared(doc)[1])
    if len(loaders) == 1:
        loader, revision = next(iter(loaders.items()))
    else:
        loader = "vanilla" if not loaders and klass == "net.minecraft.client.main.Main" else None
        revision = None
    local = None
    require(not opts.server_run_id or opts.join_local, "server_run_id_requires_local_server")
    if opts.join_local:
        local = local_server(opts.join_local, mc, opts.run, opts.server_run_id)
        opts.join = local["endpoint"]
    target = destination(opts)
    width = height = None
    if opts.resolution:
        size = re.fullmatch(r"(\d{1,5})[xX](\d{1,5})", opts.resolution)
        require(size and min(int(size[1]), int(size[2])) > 0, "invalid_resolution")
        width, height = size.groups()
    features = {
        "has_custom_resolution": bool(width),
        "is_quick_play_singleplayer": bool(opts.world),
        "is_quick_play_multiplayer": bool(opts.join),
    }
    java = jvm.select(settings.get("javaVersion", {}).get("majorVersion"), opts.java)
    resources = {}
    jvm_entries, game_entries = [], []
    for _, doc, _ in reversed(layers):
        for lib in doc.get("libraries", []):
            if not enabled(lib, features):
                continue
            if "natives" in lib and OS_NAME in lib["natives"]:
                raise Problem("legacy_native_extraction_required")
            key, path = library(lib, root)
            resources.setdefault(key, path)
    for _, doc, _ in layers:
        jvm_entries.extend(expand_entries(doc.get("arguments", {}).get("jvm", []), features))
        game_entries.extend(expand_entries(doc.get("arguments", {}).get("game", []), features))
    jar = next(
        (d / (name + ".jar") for name, _, d in reversed(layers) if (d / (name + ".jar")).is_file()),
        layers[0][2] / (layers[0][0] + ".jar"),
    )
    if settings.get("jar"):
        jar_name = segment(settings["jar"])
        jar = root / "versions" / jar_name / (jar_name + ".jar")
    classpath = [*dict.fromkeys(resources.values()), jar]
    require(all(os.pathsep not in str(p) for p in classpath), "classpath_separator_in_path")
    index = segment(settings.get("assetIndex", {}).get("id") or settings.get("assets"))
    assets = root / "assets"
    natives = game / "mcenv-natives" / platform.machine()
    required = [*classpath, assets / "indexes" / (index + ".json")]
    mapping = {
        "version_name": selected,
        "game_directory": game,
        "assets_root": assets,
        "assets_index_name": index,
        "user_type": "msa",
        "version_type": settings.get("type", "release"),
        "natives_directory": natives,
        "library_directory": root / "libraries",
        "classpath_separator": os.pathsep,
        "launcher_name": "mcenv",
        "launcher_version": "1",
        "primary_jar_name": jar.name,
        "classpath": os.pathsep.join(map(str, classpath)),
        "resolution_width": width or "",
        "resolution_height": height or "",
        "quickPlayMultiplayer": opts.join or "",
        "quickPlaySingleplayer": opts.world or "",
        "user_properties": "{}",
        "quickPlayPath": game / "quickPlay" / "mcenv.json",
        "quickPlayRealms": "",
    }
    mapping.update({k: "<session." + v + ">" for k, v in SESSION_KEYS.items()})
    log = settings.get("logging", {}).get("client")
    if log:
        log_file = assets / "log_configs" / segment(log["file"]["id"])
        required.append(log_file)
        jvm_entries.append(substitute(log["argument"], {"path": log_file}))
    # BootstrapLauncher filters by filename. An inherited profile can put the parent's
    # JAR on the classpath while retaining the child's name for --version.
    flags = []
    for entry in jvm_entries:
        if entry.startswith("-DignoreList="):
            entry = entry.replace("${version_name}.jar", "${primary_jar_name}")
        flags.append(substitute(entry, mapping))
    require(any(v in flags for v in ("-cp", "--class-path", "-classpath")), "missing_classpath_option")
    flags, heap = jvm.combine(flags, opts.jvm, opts.min_memory, opts.memory)
    game_args = [substitute(a, mapping) for a in game_entries]
    if target and not any(
        v in game_args for v in ("--quickPlaySingleplayer", "--quickPlayMultiplayer")
    ):
        require(opts.join, "quick_play_unavailable")
        m = re.fullmatch(r"(\[[0-9A-Fa-f:.]+\]|[\w.-]+)(?::(\d+))?", opts.join)
        game_args += ["--server", m[1], "--port", m[2] or "25565"]
    if width and "--width" not in game_args:
        game_args += ["--width", width, "--height", height]
    for arg in opts.game_arg:
        require(
            arg.split("=")[0] not in PROTECTED
            and not arg.startswith(("@", "--fml."))
            and not re.search(r"[\x00\r\n]", arg),
            "reserved_game_option",
        )
        game_args.append(arg)
    if getattr(opts, "virtual", False) and not opts.join and "--disableMultiplayer" not in game_args:
        game_args.append("--disableMultiplayer")
    missing = [str(p) for p in required if not p.is_file()]
    result = {
        "directory": str(game),
        "root": str(root),
        "version": selected,
        "inherits": [n for n, _, _ in layers[:-1]],
        "mc": mc,
        "loader": loader,
        "loaderVersion": revision,
        "mainClass": klass,
        "java": java,
        "heap": heap,
        "classpathEntries": len(classpath),
        "target": {"server": opts.join, "world": opts.world, "resolution": opts.resolution},
        "missingCount": len(missing),
        "missing": missing,
        "status": "missing_files" if missing else "planned",
        "launchTarget": game_args[game_args.index("--launchTarget") + 1]
        if "--launchTarget" in game_args
        else None,
    }
    if local:
        result["localServer"] = local
    if opts.details:
        result["jvm"] = jvm.visible_args(flags)
        result["game"] = jvm.visible_args(game_args)
    return result, [*flags, klass, *game_args], natives


def session_arguments(arguments):
    """Only substitute known game options. Never accept login material on the CLI."""
    require(not sys.stdin.isatty(), "session_stdin_required")
    try:
        raw = sys.stdin.buffer.read(1024 * 1024 + 1)
        require(0 < len(raw) <= 1024 * 1024, "session_stdin_required")
        data = json.loads(raw)
    except (ValueError, UnicodeError):
        raise Problem("invalid_session_input") from None
    require(isinstance(data, dict), "invalid_session_input")
    flags = {
        "--username": "name",
        "--uuid": "uuid",
        "--accessToken": "accessToken",
        "--clientId": "clientId",
        "--xuid": "xuid",
    }
    args = arguments.copy()
    for name, key in flags.items():
        if name in ("--clientId", "--xuid") and name not in args:
            continue
        require(args.count(name) == 1, "missing_or_duplicate_session_slot", option=name)
        i = args.index(name) + 1
        require(
            i < len(args) and args[i] == "<session." + key + ">", "invalid_session_slot", option=name
        )
        value = data.get(key)
        require(
            isinstance(value, str)
            and value
            and len(value) <= 65536
            and not re.search(r"[\x00-\x1f]", value),
            "missing_or_invalid_session_field",
            field=key,
        )
        args[i] = value
    return args


def pipe_start(java, args, game, *, check=False, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL):
    """Use Java @/dev/fd on POSIX so tokens are absent from both argv and files."""
    require(os.name == "posix" and Path("/dev/fd").is_dir(), "private_java_pipe_unavailable")
    require(not java["major"] or java["major"] >= 9, "argument_file_requires_java_9")

    def quote(arg):
        require(not re.search(r"[\x00\r\n]", arg), "invalid_argument")
        return '"' + arg.replace("\\", "\\\\").replace('"', '\\"') + '"\n'

    block = "".join(quote(v) for v in args).encode("utf-8")
    r, w = os.pipe()
    try:
        with os.fdopen(w, "wb") as output:
            cmd = [java["executable"]] + (["--dry-run"] if check else []) + ["@/dev/fd/" + str(r)]
            p = subprocess.Popen(
                cmd,
                cwd=game,
                pass_fds=(r,),
                stdin=subprocess.DEVNULL,
                stdout=stdout,
                stderr=stderr,
                env=jvm.clean_env(),
                start_new_session=True,
            )
            os.close(r)
            r = None
            output.write(block)
    except BrokenPipeError:
        raise Problem("java_argument_pipe_closed") from None
    finally:
        if r is not None:
            os.close(r)
    if check:
        try:
            code = p.wait(timeout=40)
        except subprocess.TimeoutExpired:
            p.terminate()
            p.wait(timeout=10)
            raise Problem("jvm_check_timeout") from None
        require(code == 0, "java_argument_pipe_failed", exitCode=code)
    return p


def launch(opts, chain, session_dir=None):
    result, args, natives = build(opts, chain)
    if not (opts.check or opts.run):
        return result
    require(
        not result["missingCount"],
        "missing_launch_files",
        count=result["missingCount"],
        files=result["missing"],
    )
    java = result["java"]
    require(
        not java["major"] or not java["requested"] or java["major"] >= java["requested"],
        "java_too_old",
        major=java["major"],
        requested=java["requested"],
    )
    game = Path(result["directory"])
    if opts.check:
        # Check the uninstrumented command line. Loading a Java agent runs code even under --dry-run.
        args, excluded = jvm.without_agents(opts, args)
        result["check"] = jvm.dry_run(java, args, game, prefix_length=args.index(result["mainClass"]))
        if excluded:
            result["check"]["excluded"] = excluded
        if os.name == "posix" and Path("/dev/fd").is_dir():
            import tempfile
            from env.diagnostics import capture
            with tempfile.TemporaryFile() as out, tempfile.TemporaryFile() as err:
                try:
                    pipe_start(java, args, game, check=True, stdout=out, stderr=err)
                except Problem as exc:
                    out.seek(0)
                    err.seek(0)
                    exc.detail["diagnostic"] = capture(out.read(), err.read())
                    raise
            result["check"]["privateArgumentPipe"] = True
        result["status"] = "checked"
    else:
        bound = session_arguments(args)
        natives.mkdir(parents=True, exist_ok=True)
        from env import supervisor
        return supervisor.start(game, opts, bound, {"version":result["version"]}, None,
                                session_dir, java=java)
    return result
