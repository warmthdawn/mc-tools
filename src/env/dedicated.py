"""Launch and initialize dedicated servers."""
import re
import subprocess
from env import jvm, properties
from common import Problem, require
from common.server import entry, regular, read_argfile, jar_metadata


def plan(root, opts):
    meta, base = entry(root, opts.jar, opts.args_file)
    user = root / "user_jvm_args.txt"
    defaults = jvm.user_options(read_argfile(regular(root, user))) if user.exists() else []
    java = jvm.select(meta.get("requested"), opts.java)
    flags, heap = jvm.combine(
        ["-Djava.awt.headless=true", *defaults], opts.jvm, opts.min_memory, opts.memory
    )
    cfg = properties.values(root / "server.properties")
    game = ["nogui"]
    if opts.port is not None:
        properties.validate("server-port", str(opts.port))
        game.extend(["--port", str(opts.port)])
    if opts.world:
        game.extend(["--world", properties.world_name(opts.world)])
    if opts.safe_mode:
        game.append("--safeMode")
    if opts.game_arg:
        for a in opts.game_arg:
            require(
                a.split("=")[0]
                not in ("--port", "--world", "--initSettings", "--help", "--universe", "--pidFile")
                and not a.startswith("@")
                and not re.search(r"[\x00\r\n]", a),
                "reserved_game_option",
            )
        game.extend(opts.game_arg)
    port = opts.port or cfg.get("server-port", "25565")
    properties.validate("server-port", str(port))
    eula = properties.accepted(root)
    world = opts.world or cfg.get("level-name", "world")
    result = {
        "directory": str(root),
        "server": meta,
        "java": java,
        "heap": heap,
        "jvm": jvm.visible_args(flags),
        "game": jvm.visible_args(game),
        "settings": {
            "bind": cfg.get("server-ip", "") or "*",
            "port": int(port),
            "world": world,
            "onlineMode": cfg.get("online-mode", "true").lower() == "true",
        },
        "eulaAccepted": eula,
        "userArguments": user.name if defaults else None,
        "argumentCount": len(base) + len(flags) + len(game),
    }
    if java["major"] and meta.get("requested") and java["major"] < meta["requested"]:
        raise Problem("java_too_old", major=java["major"], requested=meta["requested"])
    if getattr(opts, "details", False):
        result["entryArguments"] = jvm.visible_args(base)
    if getattr(opts, "check", False):
        check_flags, excluded = jvm.without_agents(opts, flags)
        result["check"] = jvm.dry_run(
            java, [*check_flags, *base, *game], root, prefix_length=len(check_flags) + len(base)
        )
        if excluded:
            result["check"]["excluded"] = excluded
    # Preserve the vendor argfile on actual launches, especially Windows where argv has a size limit.
    target = ["@" + meta["entry"]] if meta.get("launchTarget") else base
    return result, [java["executable"], *flags, *target, *game]


def mojang_jar(root, meta):
    if meta["loader"] == "vanilla":
        vanilla = root / meta["entry"]
    elif meta["loader"] in ("forge", "neoforge") and meta.get("mc"):
        mc = meta["mc"]
        vanilla = root / "libraries" / "net" / "minecraft" / "server" / mc / ("server-" + mc + ".jar")
    else:
        vanilla = root / "server.jar"
    return regular(root, vanilla)


def initialize(root, opts):
    info, _ = plan(root, opts)
    vanilla = mojang_jar(root, info["server"])
    require(
        jar_metadata(vanilla).get("mainClass")
        in ("net.minecraft.bundler.Main", "net.minecraft.server.Main"),
        "init_requires_mojang_server",
    )
    require(
        not any(
            (root / name).exists() or (root / name).is_symlink()
            for name in ("server.properties", "eula.txt")
        ),
        "already_initialized",
    )
    require(not opts.game_arg and not opts.safe_mode, "init_has_no_game_args")
    flags, _ = jvm.combine(["-Djava.awt.headless=true"], opts.jvm, opts.min_memory, opts.memory)
    argv = [info["java"]["executable"], *flags, "-jar", str(vanilla), "nogui"]
    try:
        result = subprocess.run(
            [*argv, "--initSettings"],
            cwd=root,
            env=jvm.clean_env(),
            stdin=subprocess.DEVNULL,
            capture_output=True,
            timeout=120,
        )
    except subprocess.TimeoutExpired as exc:
        from env.diagnostics import capture
        raise Problem("init_timeout", diagnostic=capture(exc.stdout, exc.stderr)) from None
    from env.diagnostics import capture
    require(
        result.returncode == 0
        and (root / "server.properties").is_file()
        and (root / "eula.txt").is_file(),
        "server_init_failed",
        exitCode=result.returncode, diagnostic=capture(result.stdout, result.stderr),
    )
    settings = ["server-ip=127.0.0.1"]
    if opts.port is not None:
        settings.append("server-port=" + str(opts.port))
    if opts.world:
        settings.append("level-name=" + properties.world_name(opts.world))
    properties.edit(root, settings, True)
    return {
        "initialized": True,
        "directory": str(root),
        "eulaAccepted": properties.accepted(root),
        "bind": "127.0.0.1",
        "port": info["settings"]["port"],
        "worldStarted": False,
    }
