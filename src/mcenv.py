"""The environment CLI owns processes. In-game operations use the Bench socket."""
import sys
if sys.version_info < (3, 11):
    sys.exit("Python 3.11+ required")

import os
from pathlib import Path
from common import LOADERS, instance, lock, network, require
from common.cli import Parser, execute
from env import client, dedicated, mods, profiles, properties, setup_client, setup_server, supervisor


def directory(p):
    p.add_argument("-C", "--directory", default=os.environ.get("MC_PACK", "."), metavar="DIR")
    return p


def java(p, game=True):
    p.add_argument("--java", help="Java executable or home")
    p.add_argument("--memory", help="maximum heap e.g. 4G")
    p.add_argument("--min-memory", help="initial heap e.g. 512M")
    p.add_argument("--jvm", action="append", default=[], help="repeat --jvm=-Dkey=value")
    if game:
        p.add_argument("--game-arg", action="append", default=[])
        p.add_argument("--ignore-saved", action="store_true")
        p.add_argument("--bench", action="store_true", help="open a fresh private Bench session")
        p.add_argument("--plugins", nargs="?", const=True, metavar="DIR",
                       help="run trusted Node modules with --bench (default DIR is INSTANCE/.mcbench/plugins)")
        p.add_argument("--startup-plugins", action="store_true", help="also enable trusted class transformations with --plugins")
    else:
        p.set_defaults(game_arg=[], safe_mode=False)


def options(p, side, action):
    init = action == "init"
    run = action in ("start", "restart")
    p.set_defaults(run=run, details=False, check=False, save=False, run_id=None)
    java(p, not init)
    if side == "server":
        entry = p.add_mutually_exclusive_group()
        entry.add_argument("--jar", help="JAR relative to server directory")
        entry.add_argument("--args-file", help="loader argument file relative to server directory")
        p.add_argument("--port", type=int)
        p.add_argument("--world")
        if not init:
            p.add_argument("--safe-mode", action="store_true")
    else:
        p.add_argument("--version")
        p.add_argument("--root", help="shared .minecraft root")
        p.add_argument("--resolution", help="WIDTHxHEIGHT")
        p.add_argument("--server-run-id", help="require this managed server with --join-local")
        conn = p.add_mutually_exclusive_group()
        conn.add_argument("--join", help="host[:port]")
        conn.add_argument("--join-local", metavar="DIR")
        conn.add_argument("--world")
        p.add_argument("--virtual", action="store_true", help="use the built virtual input agent")
    if action == "plan":
        p.add_argument("--details", action="store_true")
        p.add_argument("--check", action="store_true", help="run JVM --dry-run")
        p.add_argument("--save", action="store_true", help="remember Java, heap and resolution")
    if run:
        p.add_argument("--wait", type=int, default=0, metavar="SECONDS")
    if action == "restart":
        p.add_argument("--run-id", required=True, help="current run, before restarting")
        p.add_argument("--timeout", type=int, default=60, help="maximum time for the old run to exit")


def parse():
    parser = Parser(prog="mcenv", description="Prepare isolated instances and own local game processes.")
    sub = parser.add_subparsers(dest="op", required=True)
    inspect = directory(sub.add_parser("inspect", help="identify a local instance or pack manifest"))
    inspect.add_argument("--from", dest="manifest", help="local .mrpack, CurseForge ZIP or JSON manifest")
    inventory = directory(sub.add_parser("mods", help="list, compare or trace local mod declarations offline"))
    for p in (inspect, inventory):
        p.add_argument("--mc")
        p.add_argument("--loader", choices=LOADERS)
        p.add_argument("--loader-version")
        p.add_argument("--side", choices=("client", "server"))
    mods.options(inventory)
    sub.add_parser("list", help="list managed clients and servers").add_argument("--all", action="store_true")
    diag = directory(sub.add_parser("diagnose", help="read complete redacted exceptions, console and crash reports"))
    diag.add_argument("--run-id", help="managed run, defaults to the current or last run")
    diag.add_argument("--local", action="store_true", help="read unmanaged instance logs without claiming a run")
    diag.add_argument("--source", help="one source, e.g. stderr or logs/latest.log")
    diag.add_argument("--full", action="store_true", help="include non-error lines as well")
    session = directory(sub.add_parser("session", help="locate the Host socket of one managed run"))
    session.add_argument("--run-id")
    host = directory(sub.add_parser("host", help="inspect Host installation or add built artifacts"))
    lifecycle = host.add_mutually_exclusive_group()
    lifecycle.add_argument("--install", action="store_true", help="only add missing JARs")
    lifecycle.add_argument("--upgrade", action="store_true", help="upgrade unchanged, mcenv-managed Host files")
    lifecycle.add_argument("--rollback", action="store_true", help="restore the previous Host transaction")
    lifecycle.add_argument("--uninstall", action="store_true", help="remove only unchanged, mcenv-managed files")
    host.add_argument("--extension", choices=sorted(setup_client.EXTENSIONS), action="append", default=[],
                      help="show build, platform and required mod versions, or select for install/upgrade")
    for side in ("client","server"):
        commands = sub.add_parser(side, help="manage a local " + side)
        ops = commands.add_subparsers(dest="action", required=True)
        if side == "client":
            p = directory(ops.add_parser("init", help="isolate an installed version or fetch a vanilla client"))
            source = p.add_mutually_exclusive_group(required=True)
            source.add_argument("--from", dest="source", metavar="CLIENT")
            source.add_argument("--root", help="use with --version")
            source.add_argument("--mc", help="download this vanilla version")
            p.add_argument("--version")
            p.add_argument("--copy", action="append", choices=setup_client.CONTENT, default=[],
                            help="also copy one content directory from --from, repeatable")
            p.add_argument("--offline", action="store_true")
        else:
            p = directory(ops.add_parser("install", help="prepare server files without starting a world"))
            p.add_argument("--from", dest="source", help="client directory or pinned pack")
            p.add_argument("--mc")
            p.add_argument("--loader", choices=("vanilla","forge","neoforge","fabric"))
            p.add_argument("--loader-version")
            p.add_argument("--java")
            p.add_argument("--offline", action="store_true")
            options(directory(ops.add_parser("init", help="create settings, leave EULA untouched")), side,"init")
            cfg = directory(ops.add_parser("config", help="preview or apply server.properties changes"))
            cfg.add_argument("--set", dest="changes", action="append", default=[], metavar="KEY=VALUE")
            cfg.add_argument("--apply", action="store_true")
        for action, help_text in (("plan","resolve version and JVM options"),
                                  ("start","start with a new run ID"),("restart","replace a known managed run")):
            options(directory(ops.add_parser(action, help=help_text)), side, action)
        for action in ["status","wait","stop"] + (["command"] if side=="server" else []):
            p = directory(ops.add_parser(action, help=action + " a managed " + side))
            p.add_argument("--run-id", required=action in ("stop","command"))
            if action in ("wait","stop"):
                p.add_argument("--timeout", type=int, default=60)
            if action == "command":
                p.add_argument("line", help="one console line, without slash")
    opts = parser.parse_args()
    require(not hasattr(opts, "run_id") or opts.run_id is None or opts.run_id.strip(), "empty_run_id")
    return opts


def run(args):
    if args.op == "list":
        return {"runs":supervisor.runs(args.all)}
    if args.op in ("inspect", "mods"):
        return mods.run(args)
    root = Path(args.directory).expanduser().resolve()
    instance.outside_instance(root)
    if args.op == "diagnose":
        require(root.is_dir(), "instance_not_found", directory=str(root))
        return supervisor.diagnose(root, args)
    if args.op == "session":
        return supervisor.session(root, args.run_id)
    if args.op == "host":
        return setup_client.host(root, args)
    action = args.action
    if action == "install" or (action == "init" and args.op == "client"):
        network.OFFLINE = args.offline
        setup = setup_server.install_server if args.op == "server" else setup_client.initialize
        return {"action":action, **setup(root, args)}
    require(root.is_dir(), "instance_not_found", directory=str(root))
    if action in ("status","wait","stop","command"):
        return {"action":action, **supervisor.manage(root, args)}
    if action == "config":
        if args.apply:
            with lock(root):
                result = properties.edit(root, args.changes, True)
        else:
            result = properties.edit(root, args.changes)
        return {"action":action, **result}
    if action == "init":
        with lock(root):
            return {"action":action, **dedicated.initialize(root, args)}
    chain = client.profile_chain(args) if args.op == "client" else None
    opts, profile = profiles.prepare(args, root, chain[2][-1][0] if chain else None)
    if opts.run:
        require(0 <= opts.wait <= 3600, "timeout_out_of_range")
    session_dir = setup_client.configure(root, opts)
    if chain:
        result = client.launch(opts, chain, session_dir)
    else:
        result, argv = dedicated.plan(root, opts)
        if opts.run:
            require(result["eulaAccepted"], "eula_not_accepted", file=str(root / "eula.txt"),
                    url="https://www.minecraft.net/eula", started=False)
            result = supervisor.start(root, opts, argv, result["settings"], result["server"], session_dir)
    return {"action":action, **result, "profile":profiles.finish(profile)}


if __name__ == "__main__":
    sys.exit(execute("mcenv", parse, run))
