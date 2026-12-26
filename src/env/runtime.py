"""Command surface for Java launch planning and local server lifecycle."""

from __future__ import annotations

from pathlib import Path

from env import dedicated
from common import lock
from common import instance
from common import network
from env import properties
from common import require


def common(parser):
    parser.add_argument("-C", "--directory", default=".", help="game or server directory")
    return parser


def jvm_options(parser, game=True):
    parser.add_argument("--java", help="Java executable or Java home")
    parser.add_argument("--memory", "--xmx", dest="memory", help="maximum heap, e.g. 4G")
    parser.add_argument("--min-memory", "--xms", dest="min_memory", help="initial heap, e.g. 512M")
    parser.add_argument(
        "--jvm", action="append", default=[], help="one argument, e.g. --jvm=-Dfile.encoding=UTF-8"
    )
    if game:
        parser.add_argument(
            "--game-arg",
            action="append",
            default=[],
            help="one extra game argument, e.g. --game-arg=--fullscreen",
        )
    else:
        parser.set_defaults(game_arg=[], safe_mode=False)


def profile_options(parser, write):
    parser.add_argument(
        "--ignore-saved", action="store_true", help="ignore mcenv's saved defaults for this call"
    )
    if write:
        parser.add_argument(
            "--save",
            action="store_true",
            help="remember Java, JVM, heap and resolution for this target",
        )


def register(sub):
    client = common(
        sub.add_parser("launch", help="plan a local client launch, optionally --check or --run")
    )
    jvm_options(client)
    profile_options(client, True)
    client.add_argument("--version", help="installed version ID under the launcher root")
    client.add_argument(
        "--root", help="shared .minecraft root containing libraries, versions and assets"
    )
    client.add_argument("--resolution", help="WIDTHxHEIGHT")
    connect = client.add_mutually_exclusive_group()
    connect.add_argument("--join", "--server", dest="join", help="multiplayer hostname[:port]")
    connect.add_argument("--join-local", metavar="DIR", help="read the endpoint of a local server")
    client.add_argument("--run-id", help="require the same managed run when using --join-local")
    connect.add_argument("--world", help="single-player world folder name")
    client.add_argument(
        "--details", action="store_true", help="include redacted expanded argument arrays"
    )
    action = client.add_mutually_exclusive_group()
    action.add_argument(
        "--check", action="store_true", help="run Java --dry-run without invoking game code"
    )
    action.add_argument(
        "--run", action="store_true", help="invoke installed client with session JSON on stdin"
    )
    server = sub.add_parser("server", help="install, configure and operate a local dedicated server")
    operations = server.add_subparsers(dest="action", required=True)
    setup = common(
        operations.add_parser("install", help="prepare a new local server without starting a world")
    )
    setup.add_argument("--mc", help="exact Minecraft version")
    setup.add_argument("--loader", choices=("vanilla", "forge", "neoforge", "fabric"))
    setup.add_argument("--loader-version", help="exact loader version e.g. 47.4.0")
    setup.add_argument(
        "--from",
        dest="source",
        help="infer MC and loader from a client directory, pack manifest, archive or pinned URL",
    )
    setup.add_argument("--java", help="Java executable or home to run the official installer")
    setup.add_argument(
        "--offline", action="store_true", help="only reuse installed files or cached vanilla releases"
    )
    for name, description in (
        ("plan", "resolve Java, heap, server entry and world without starting the server"),
        ("init", "generate initial settings for a trusted new server, bound to loopback"),
        ("start", "start in the background and return a runId"),
    ):
        p = common(operations.add_parser(name, help=description))
        jvm_options(p, game=name != "init")
        entry = p.add_mutually_exclusive_group()
        entry.add_argument("--jar", help="server JAR relative to the instance")
        entry.add_argument("--args-file", help="Forge or NeoForge Java argument file")
        p.add_argument(
            "--port", type=int, help="initial port" if name == "init" else "override port for this run"
        )
        p.add_argument("--world", help="world folder name under the server directory")
        if name != "init":
            p.add_argument("--safe-mode", action="store_true", help="pass --safeMode to the server")
        if name == "plan":
            p.add_argument(
                "--check",
                action="store_true",
                help="run Java --dry-run without invoking the server main method",
            )
            p.add_argument(
                "--details",
                action="store_true",
                help="also show expanded arguments from the server entry",
            )
        if name in ("plan", "start"):
            profile_options(p, name == "plan")
        if name == "start":
            p.add_argument(
                "--wait",
                type=int,
                default=0,
                metavar="SECONDS",
                help="wait for server readiness, default 0",
            )
    cfg = common(operations.add_parser("config", help="preview changes to server.properties"))
    cfg.add_argument("--set", dest="changes", action="append", default=[], metavar="KEY=VALUE")
    cfg.add_argument("--apply", action="store_true", help="write the specified keys to disk")
    for name, description in (
        ("status", "read the current or last managed run"),
        ("wait", "wait for a managed server to be ready"),
        ("logs", "read recent server lines, optionally from a cursor"),
        ("stop", "send stop and wait for a clean exit"),
        ("command", "send one line to the server console"),
    ):
        ctl = common(operations.add_parser(name, help=description))
        ctl.add_argument("--run-id", help="act only if this is still the current run")
        if name in ("wait", "stop"):
            ctl.add_argument("--timeout", type=int, default=60)
        if name == "logs":
            ctl.add_argument("--limit", type=int, default=25)
            ctl.add_argument("--after", type=int, help="previous cursor or command's readAfter")
        if name == "command":
            ctl.add_argument("line", help="one server-console command without a leading slash")


def run(args):
    if args.op == "launch":
        from env import client
        from env import profiles

        chain = client.profile_chain(args)
        game, _, layers = chain
        instance.outside_instance(game)
        args, profile = profiles.prepare(args, game, layers[-1][0])
        result = client.launch(args, chain)
        result["profile"] = profiles.finish(profile)
        return result
    root = Path(args.directory).expanduser().resolve()
    instance.outside_instance(root)
    action = args.action
    if action == "install":
        from env import setup_server

        network.OFFLINE = args.offline
        return {"action": action, **setup_server.install_server(root, args)}
    require(root.is_dir(), "instance_not_found", directory=str(root))
    if action in ("plan", "start"):
        from env import profiles

        args, profile = profiles.prepare(args, root, None)
    if action == "plan":
        result = dedicated.plan(root, args)[0]
    elif action == "config":
        if args.apply:
            with lock(root):
                result = properties.edit(root, args.changes, True)
        else:
            result = properties.edit(root, args.changes)
    elif action == "init":
        with lock(root):
            result = dedicated.initialize(root, args)
    else:
        from env import supervisor

        result = supervisor.manage(root, args)
    if action in ("plan", "start"):
        result["profile"] = profiles.finish(profile)
    return {"action": action, **result}
