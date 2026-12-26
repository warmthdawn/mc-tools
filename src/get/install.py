"""Content-addressed plans. Applying one never consults a remote service."""

from __future__ import annotations

import os
import contextlib
import re
import shutil
import tempfile
from pathlib import Path

from common import instance
from common import network
from get import packs
from get import resolver
from get import workspace
from common import (
    SCHEMA,
    lock,
    Problem,
    atomic,
    cache_root,
    canonical,
    file_hash,
    fingerprint,
    read_json,
    require,
)


def plan(root, args):
    instance.outside_instance(root)
    source, ref = packs.reference(args.pack) if args.pack else (None, None)
    target = instance.inspect(
        root, args.mc, args.loader, args.side, ref, partial=True, loader_version=args.loader_version
    )
    require(target["mc"], "target_required", missing=["--mc"])
    ws = workspace.Workspace(root, target)
    if ref and not args.spec:
        items, skipped = packs.locked(source, ref, target["side"], args.optional)
        rows = ws.prepare_locked(items)
        probes = len(items)
    else:
        require(args.spec, "spec_required")
        require(not args.optional, "optional_requires_whole_pack")
        locked = None
        if ref:
            if source == "cf":
                require(len(ref["files"]) <= 4096, "too_many_manifest_entries")
                items = [{"project": "cf:" + str(r["projectID"]), "version": str(r["fileID"])}
                         for r in ref["files"]]
            else:
                items, _ = packs.locked(source, ref, target["side"], True)
            locked = {row["project"]: row for row in items}
            require(len(locked) == len(items), "ambiguous_manifest_project")
        solver = resolver.Solver(ws, args.channel, locked)
        rows, skipped = solver.solve(args.spec)
        probes = solver.probes
    notices = ws.notices + ws.verify(rows, final=True)
    # Store enough to explain the decision without retaining remote URLs or API keys.
    files = []
    for row in rows:
        desc = row["desc"]
        facts = {k: v for k, v in row.items() if k not in ("deps", "desc", "url")}
        facts["ids"] = desc["ids"]
        facts["bundled"] = desc.get("bundled", {})
        facts["rules"] = desc["rules"]
        facts["declaredBy"] = desc["format"]
        facts["pins"] = {
            d["key"]: d["pin"]
            for d in row.get("deps", [])
            if d["type"] == "required" and d["key"] and d["pin"]
        }
        files.append(facts)
    doc = {
        "schema": SCHEMA,
        "directory": str(root),
        "target": target,
        "before": fingerprint(ws.files),
        "files": files,
        "skipped": skipped,
        "notices": notices,
        "probes": probes,
    }
    if ref:
        doc["manifest"] = {
            "name": ref.get("name"),
            "version": ref.get("versionId") or ref.get("version"),
            "format": source,
            "hash": fingerprint(ref),
        }
    identifier = fingerprint(doc)[:24]
    atomic(cache_root() / "plans" / (identifier + ".json"), canonical(doc))
    return identifier, doc


def load(identifier):
    require(re.fullmatch("[0-9a-f]{24}", identifier), "invalid_plan_id")
    path = cache_root() / "plans" / (identifier + ".json")
    require(path.is_file(), "plan_not_found", plan=identifier)
    doc = read_json(path)
    require(doc.get("schema") == SCHEMA and fingerprint(doc)[:24] == identifier, "plan_changed")
    return doc


def report(identifier, doc):
    add = [r for r in doc["files"] if r["action"] == "add"]
    keys = ("action", "project", "slug", "version", "number", "path", "why")
    concise = [{k: row[k] for k in keys if k in row} for row in doc["files"][:10]]
    review = [
        n
        for n in doc["notices"]
        if n["code"]
        in (
            "manifest_range_disagreement",
            "unresolved_mod_id",
            "unverified_range",
            "incomplete_dependencies",
            "loader_version_unknown",
            "unreadable_metadata",
            "limited_metadata",
        )
    ]
    notes = [*review, *(n for n in doc["notices"] if n not in review)]
    return {
        "plan": identifier,
        "directory": doc["directory"],
        "status": "review" if review else "ready" if add else "unchanged",
        "target": {k: doc["target"].get(k) for k in ("mc", "loader", "loaderVersion", "side")},
        "add": len(add),
        "keep": len(doc["files"]) - len(add),
        "bytes": sum(r["size"] for r in add),
        "skipped": len(doc["skipped"]),
        "noticeCount": len(notes),
        "notices": notes[:5],
        "files": concise,
        "more": max(0, len(doc["files"]) - len(concise)),
    }


def precondition(root, doc):
    expected = doc["target"]
    current = instance.inspect(
        root,
        expected["mc"],
        expected["loader"],
        expected["side"],
        partial=True, loader_version=expected.get("loaderVersion"),
    )
    sources = [fact for fact in expected["evidence"] if fact["source"] != "--from"]
    require(
        current["evidence"] == sources and fingerprint(instance.snapshot(root)) == doc["before"],
        "stale_plan",
        hint="Re-plan against the current directory.",
    )


def apply(identifier, doc, directory=None):
    root = instance.directory(directory or doc["directory"])
    require(str(root) == doc["directory"], "wrong_instance", expected=doc["directory"])
    instance.outside_instance(root)
    new = [row for row in doc["files"] if row["action"] == "add"]
    with lock(root):
        precondition(root, doc)
        if not new:
            return {"plan": identifier, "added": 0, "kept": len(doc["files"])}
        with tempfile.TemporaryDirectory(prefix=".mcget-", dir=root) as tmp:
            stage = []
            for i, row in enumerate(new):
                rel = workspace.path_of(row)
                require(rel == row["path"], "invalid_plan_path")
                path = network.object_path(row["algorithm"], row["digest"])
                require(path.is_file() and not path.is_symlink(), "cache_miss", file=row["file"])
                copy = Path(tmp) / str(i)
                shutil.copyfile(path, copy)
                require(
                    copy.stat().st_size == row["size"] and file_hash(copy) == row["sha512"],
                    "cache_changed",
                    file=row["file"],
                )
                stage.append((copy, root / rel))
            precondition(root, doc)
            linked, made = [], []
            try:
                for copy, dest in stage:
                    if not dest.parent.exists():
                        dest.parent.mkdir()
                        made.append(dest.parent)
                    require(
                        not dest.parent.is_symlink() and dest.parent.resolve().parent == root,
                        "unsafe_directory",
                    )
                    # Hard-link a private copy, never the shared cache. link() cannot overwrite.
                    try:
                        os.link(copy, dest)
                    except FileExistsError:
                        raise Problem("destination_appeared", file=dest.name) from None
                    linked.append((copy, dest))
            except BaseException:
                for copy, dest in reversed(linked):
                    with contextlib.suppress(OSError):
                        if (
                            not dest.is_symlink()
                            and not dest.parent.is_symlink()
                            and copy.samefile(dest)
                        ):
                            dest.unlink()
                for folder in reversed(made):
                    with contextlib.suppress(OSError):
                        folder.rmdir()
                raise
    return {
        "plan": identifier,
        "added": len(new),
        "kept": len(doc["files"]) - len(new),
        "directory": str(root),
    }


def explain(doc, selector):
    rows = doc["files"]
    index = {r["project"]: r for r in rows}
    found = [
        r
        for r in rows
        if selector
        in [
            r.get("slug"),
            r["project"],
            r["project"].split(":")[-1],
            r["file"],
            r["path"],
            r["version"],
            *r["ids"],
            *r.get("bundled", {}),
        ]
    ]
    require(found, "not_in_plan", selector=selector)
    require(len(found) == 1, "ambiguous_selector", choices=[r["path"] for r in found])
    row = found[0]

    def label(item):
        return item.get("slug") or item["file"]

    reasons = []
    for src in row["why"]:
        if src in index:
            parent = index[src]
            reasons.append(
                {
                    "requiredBy": label(parent),
                    "platformVersionPin": parent.get("pins", {}).get(row["project"]),
                }
            )
        else:
            reasons.append({"source": src})
    constraints = []
    children = row.get("bundled", {})
    for parent in rows:
        for rule in parent["rules"]:
            if rule["id"] in row["ids"] or (
                rule["id"] in children and rule["id"] in (selector, row.get("supplies"))
            ):
                constraints.append(
                    {
                        "file": parent["path"],
                        "descriptor": parent["declaredBy"],
                        "relation": "breaks" if rule["breaks"] else "requires",
                        "id": rule["id"],
                        "range": rule["spec"],
                    }
                )
    return {
        "path": row["path"],
        "action": row["action"],
        "project": row["project"],
        "version": row["version"],
        "provides": row["ids"],
        "reasons": reasons,
        "bundled": {k: v for k, v in children.items() if k in (selector, row.get("supplies"))},
        "constraints": constraints,
        "sha512": row["sha512"],
    }
