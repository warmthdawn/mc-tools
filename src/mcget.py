"""mcget. One JSON response per operation. Execution requires an explicit command."""

import sys

if sys.version_info < (3, 11):
    print('{"ok":false,"error":{"code":"python_3_11_required"}}')
    sys.exit(2)

import os

from get import install
from common import instance
from common import network
from get import packs
from get import providers
from common import LOADERS, require
from common.cli import Parser, execute


def parse():
    parser = Parser(
        prog="mcget", description="Resolve Minecraft content, project links and releases."
    )
    sub = parser.add_subparsers(dest="op", required=True)
    for action in ("info", "identify"):
        p = sub.add_parser(action, help="Get project links or inspect a local archive")
        p.add_argument("value", metavar="PROJECT" if action == "info" else "JAR")
        access = p.add_mutually_exclusive_group()
        access.add_argument("--offline", action="store_true")
        access.add_argument("--fresh", action="store_true")
        if action == "identify":
            p.add_argument("--source", choices=("mr", "cf"), help="opt in to digest lookup")
        else:
            p.add_argument("--limit", type=int, default=5)
    for name, help_text in [
        ("inspect", "read local target or pack declarations"),
        ("search", "find projects and return unambiguous specs"),
        ("versions", "list compatible releases and pins for one project"),
        ("plan", "resolve and cache files without modifying the instance"),
        ("why", "explain one file, name, platform ID or mod ID from a plan"),
        ("show", "read a cached plan, including declarations and hashes"),
        ("apply", "apply cached bytes to their original directory without network"),
        ("add", "plan and apply in one operation"),
    ]:
        p = sub.add_parser(name, help=help_text)
        if name in ("why", "show"):
            p.add_argument("id")
            if name == "why":
                p.add_argument("selector")
            else:
                p.add_argument("--notices", action="store_true", help="return only issues for review")
            continue
        p.add_argument(
            "-C",
            "--directory",
            default=None if name == "apply" else os.environ.get("MC_PACK", "."),
            help="instance directory (or mods/)",
        )
        if name == "apply":
            p.add_argument("id")
            continue
        p.add_argument("--mc", help="Minecraft version when unknown")
        p.add_argument("--loader", choices=LOADERS)
        p.add_argument("--loader-version", help="exact installed loader version, if known")
        p.add_argument(
            "--side",
            choices=("client", "server"),
            help="auto-detect installed server, otherwise client",
        )
        if name in ("inspect", "plan", "add"):
            p.add_argument(
                "--from",
                dest="pack",
                help="pinned pack page, local .mrpack, CurseForge zip or manifest",
            )
        p.add_argument("--offline", action="store_true", help="only read the local cache")
        p.add_argument("--fresh", action="store_true", help="refresh catalog metadata")
        if name == "inspect":
            continue
        if name in ("search", "versions"):
            p.add_argument("query")
            p.add_argument("--limit", default=5, type=int)
        if name == "search":
            p.add_argument("--source", choices=("mr", "cf", "mcmod"), default="mr")
            p.add_argument("--kind", choices=tuple(providers.FOLDERS), default="mod")
        if name in ("plan", "add"):
            p.add_argument("spec", nargs="*", help="slug, mr:ID, cf:ID, @version pin or project URL")
            p.add_argument("--channel", choices=providers.CHANNELS, default="release")
            p.add_argument("--optional", action="store_true", help="include optional pack files")
    return parser.parse_args()


def run(args):
    op = args.op
    if op in ("info", "identify"):
        from get import info
        network.OFFLINE, network.FRESH = args.offline, args.fresh
        return info.identify(args.value, args.source) if op == "identify" else info.project(args.value, args.limit)
    if op in ("show", "why", "apply"):
        doc = install.load(args.id)
        if op == "why":
            return install.explain(doc, args.selector)
        if op == "show":
            return {"plan": args.id, "notices": doc["notices"]} if args.notices else doc
        return {**install.apply(args.id, doc, args.directory), "status": "applied", "applied": True}
    network.OFFLINE = getattr(args, "offline", False)
    network.FRESH = getattr(args, "fresh", False)
    require(not (network.OFFLINE and network.FRESH), "conflicting_network_flags")
    if op == "search" and args.source == "mcmod":
        from get import info
        return info.encyclopedia(args.query, args.limit)
    root = instance.directory(args.directory)
    if op in ("plan", "add"):
        plan_id, doc = install.plan(root, args)
        summary = install.report(plan_id, doc)
        if summary["status"] == "review":
            return {**summary, "next": ["mcget", "show", plan_id, "--notices"], "applied": False}
        if op == "add":
            return {
                **summary,
                **install.apply(plan_id, doc, root),
                "status": "applied",
                "applied": True,
            }
        return {**summary, **({"next": ["mcget", "apply", plan_id]} if summary["add"] else {}), "applied": False}
    if getattr(args, "pack", None) and args.pack.startswith("https://"):
        instance.outside_instance(root)
    data = packs.reference(args.pack)[1] if getattr(args, "pack", None) else None
    target = instance.inspect(
        root,
        args.mc,
        args.loader,
        args.side,
        data,
        partial=True,
        loader_version=args.loader_version,
    )
    if op == "inspect":
        result = {"target": target, "directory": str(root)}
        if data:
            result["manifest"] = {
                "name": data.get("name"),
                "version": data.get("versionId") or data.get("version"),
                "files": len(data["files"]),
            }
        return result
    require(1 <= args.limit <= 30, "invalid_limit")
    if op == "search":
        return {
            "target": target,
            "matches": providers.search(args.query, target, args.source, args.limit, args.kind),
        }
    src, name, pin = providers.parse_spec(args.query)
    meta = providers.resolve_name(src, name, target)
    versions = providers.candidates(meta, target)
    if pin:
        versions = [v for v in versions if pin in (v["number"], v["version"])]
    return {
        "target": target,
        "project": meta,
        "total": len(versions),
        "matches": [
            {
                "spec": meta["key"] + "@" + v["version"],
                **{k: v[k] for k in ("number", "channel", "file", "size", "deps")},
            }
            for v in versions[: args.limit]
        ],
    }


if __name__ == "__main__":
    sys.exit(execute("mcget", parse, run))
