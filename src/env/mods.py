"""Read-only views of local mod declarations. No catalog calls or class loading."""
from __future__ import annotations

from collections import Counter, defaultdict, deque
from pathlib import Path

from common import Problem, declarations, instance, modfile, require


def options(p):
    mode = p.add_mutually_exclusive_group()
    mode.add_argument("--jar", help="identify one archive, including its SHA-512 and declared links")
    filter_by = p.add_mutually_exclusive_group()
    filter_by.add_argument("--id", action="append", help="exact ID, alias or bundled ID, repeatable")
    filter_by.add_argument("--text", help="filter by ID, name or archive filename")
    mode.add_argument("--deps", metavar="ID", help="outgoing dependencies")
    mode.add_argument("--why", metavar="ID", help="reverse dependencies, including absent targets")
    mode.add_argument("--issues", action="store_true", help="unresolved dependencies and conflicts")
    mode.add_argument("--diff", metavar="DIR", help="changes from this instance to another directory")
    p.add_argument("--top-level", action="store_true", help="only compare directly installed IDs with --diff")
    p.add_argument("--tree", action="store_true", help="follow transitive --deps or --why")
    p.add_argument("--optional", action="store_true", help="include optional declarations on dependency edges")
    p.add_argument("--all", action="store_true", help="also list disabled archives")
    p.add_argument("--details", action="store_true", help="include names, aliases and bundled IDs")
    p.add_argument("--offset", type=int, default=0)
    p.add_argument("--limit", type=int, default=50)


def inspect(root, args):
    doc = instance.archive(Path(args.manifest).expanduser())[1] if getattr(args, "manifest", None) else None
    target = instance.inspect(root, args.mc, args.loader, args.side, doc, partial=True,
                              loader_version=args.loader_version)
    result = {"target": target, "directory": str(root)}
    if doc:
        result["manifest"] = {"name": doc.get("name"), "version": doc.get("versionId") or doc.get("version"),
                              "files": len(doc["files"])}
    return result


def scan(root, target):
    files, issues = {}, []
    for path in sorted((root / "mods").glob("*"), key=lambda f: f.name):
        if not path.name.lower().endswith((".jar", ".jar.disabled")):
            continue
        key = "mods/" + path.name
        try:
            modfile.regular(path)
            before = modfile.stamp(path)
            desc = declarations.read(path, target, details=True)
            require(before == modfile.stamp(path), "file_changed")
            issues.extend({**issue, "file": key} for issue in desc.get("issues", []))
            if desc["format"] in ("unknown", "quilt-id-only", "other-loader") or not (desc["ids"] or desc.get("bundled")):
                issues.append({"file": key, "code": "limited_metadata", "format": desc["format"],
                               **({"found": desc["descriptors"]} if "descriptors" in desc else {})})
        except (Problem, OSError) as exc:
            issues.append({**(exc.detail if isinstance(exc, Problem) else {"code": "read_failed"}), "file": key})
            desc = {"ids": {}, "format": "unreadable", "rules": []}
        desc["disabled"] = key.lower().endswith(".disabled")
        side = desc.get("side")
        desc["active"] = not desc["disabled"] and side in (None, "*", target["side"])
        files[key] = desc
    return files, issues


def listing(files, args):
    for file, d in files.items():
        if d["disabled"] and not args.all:
            continue
        ids = d["ids"]
        bundled = d.get("bundled", {})
        if args.text and args.text.casefold() not in " ".join(
            (file, *ids, *bundled, *(str(n) for n in d.get("names", {}).values()))
        ).casefold():
            continue
        if args.id and not any(k in ids or k in bundled for k in args.id):
            continue
        row = {"file": file, "ids": {k: v for k, v in ids.items() if k not in d.get("aliases", [])}}
        if d["disabled"]:
            row["disabled"] = True
        if d.get("side") in ("server", "client"):
            row["side"] = d["side"]
        if args.details or not ids:
            row["format"] = d["format"]
            if d.get("bundlePaths"):
                row["bundlePaths"] = d["bundlePaths"]
            if d.get("names"):
                row["names"] = d["names"]
        for name in ("bundled", "aliases"):
            if d.get(name):
                matched = [k for k in d[name] if (args.id and k in args.id)
                           or (args.text and args.text.casefold() in k.casefold())]
                if args.details:
                    row[name] = d[name]
                elif matched:
                    row[name] = matched if name == "aliases" else {k: bundled[k] for k in matched}
        yield row


def providers(files, *, top_level=False):
    ids, nested = defaultdict(list), defaultdict(list)
    for file, desc in files.items():
        if desc["active"]:
            for key, version in desc["ids"].items():
                row = {"file": file, "version": version}
                if key in desc.get("aliases", []):
                    if top_level:
                        continue
                    row["aliasOf"] = next(iter(desc["ids"]))
                ids[key].append(row)
            if top_level:
                continue
            for key, version in desc.get("bundled", {}).items():
                nested[key].append({"file": file, "version": version, "bundled": True,
                                    "via": desc["bundlePaths"][key]})
    return {**nested, **ids}


def dependencies(files, target, args, result):
    index = providers(files)
    index["minecraft"] = [{"version": target["mc"]}]
    loader = target["loader"]
    if loader:
        key = {"fabric": "fabricloader", "quilt": "quilt_loader"}.get(loader, loader)
        index[key] = [{"version": target["loaderVersion"]}]
    incomplete = any(i["code"] == "incomplete_bundle" for d in files.values() if d["active"]
                     for i in d.get("issues", []))
    edges = defaultdict(list)
    for file, d in files.items():
        if not d["active"]:
            continue
        for rule in d["rules"] + (d.get("optional", []) if args.optional else []):
            key, src, spec = rule["id"], rule["from"], rule["spec"]
            kind = rule.get("kind", "incompatible" if rule.get("breaks") else "required")
            entries = index.get(key, [])
            states = [declarations.matches(r["version"], spec) for r in entries]
            if not entries and incomplete:
                status = "unknown"
            elif not entries:
                status = "missing" if kind == "required" else "absent"
            elif rule.get("rangeKind") == "unrecognized" or None in states or len(set(states)) != 1:
                status = "unknown"
            elif kind in ("incompatible", "conflicts"):
                status = "conflict" if states[0] else "ok"
            else:
                status = "ok" if states[0] else "mismatch"
            row = {"from": src, "to": key, "kind": kind, "range": spec, "status": status}
            if incomplete and not entries:
                row["reason"] = "incomplete_bundle"
            if "rawRange" in rule:
                row.update(rawRange=rule["rawRange"], rangeKind=rule["rangeKind"])
            if entries:
                row["found"] = entries
            if args.details or args.why or args.issues:
                row["file"] = file
            edges[key if args.why else src].append(row)
            if args.why and len(entries) == 1 and entries[0].get("aliasOf") not in (None, key):
                edges[entries[0]["aliasOf"]].append(row)
    if args.issues:
        for key, rows in sorted(index.items()):
            if len(rows) > 1 and not rows[0].get("bundled"):
                yield {"id": key, "status": "duplicate", "found": rows}
        for values in edges.values():
            yield from (row for row in values if row["status"] not in ("ok", "absent"))
        return
    root = args.why or args.deps
    if args.why:
        require(root in index or root in edges, "unknown_mod_id", id=root)
    if args.deps:
        require(root in index, "unknown_mod_id", id=root)
        require(not any(r.get("bundled") for r in index[root]), "bundled_edges_unavailable", id=root,
                found=index[root])
    def canonical(key):
        src = index.get(key, [])
        if not args.why and len(src) == 1:
            return src[0].get("aliasOf", key)
        return key
    actual = canonical(root)
    if actual != root:
        result["resolved"] = {"id": root, "aliasOf": actual, "file": index[root][0]["file"]}
    queue, seen = deque([(actual, 1)]), {actual}
    while queue:
        key, depth = queue.popleft()
        for row in edges[key]:
            if args.tree and not args.why and row.get("found") and row["found"][0].get("bundled"):
                row = {**row, "terminal": "bundled_edges_unavailable"}
            yield dict(row, depth=depth) if args.tree else row
            adjacent = canonical(row["from"] if args.why else row["to"])
            if args.tree and adjacent not in seen and row["kind"] not in ("incompatible", "conflicts"):
                seen.add(adjacent)
                queue.append((adjacent, depth + 1))


def diff(files, other, top_level):
    left, right = providers(files, top_level=top_level), providers(other, top_level=top_level)
    for key in sorted(left.keys() | right.keys()):
        if left.get(key) != right.get(key):
            yield {"id": key, "before": left.get(key, []), "after": right.get(key, [])}


def filtered(rows, args):
    for row in rows:
        keys = {row.get(k) for k in ("id", "from", "to")} - {None}
        if args.id and not keys.intersection(args.id):
            continue
        if args.text:
            names = [p["file"] for field in ("before", "after", "found") for p in row.get(field, []) if "file" in p]
            if args.text.casefold() not in " ".join([*keys, row.get("file", ""), *names]).casefold():
                continue
        yield row


def run(args):
    if args.op == "mods":
        trace = args.why or args.deps
        require(not (args.id or args.text) or not (trace or args.jar), "filter_requires_list_diff_or_issues")
        require(not args.top_level or args.diff, "top_level_requires_diff")
        require(not args.tree or trace, "tree_requires_deps_or_why")
        require(not args.optional or trace or args.issues, "optional_requires_dependency_view")
        require(not args.all or not (trace or args.issues or args.diff or args.jar), "all_requires_list")
        require(1 <= args.limit <= 10000 and args.offset >= 0, "invalid_pagination")
        if args.jar:
            jar = Path(args.jar).expanduser()
            if not jar.is_absolute():
                jar = instance.directory(args.directory) / jar
            return modfile.identify(jar)
    root = instance.directory(args.directory)
    result = inspect(root, args)
    if args.op == "inspect":
        return result
    target = result["target"]
    files, issues = scan(root, target)
    result.update(scope="local-declarations", archives=len(files),
                  disabled=sum(d["disabled"] for d in files.values()))
    if args.diff:
        other = instance.directory(args.diff)
        other_target = instance.inspect(other, side=args.side, partial=True)
        after, problems = scan(other, other_target)
        issues.extend({**issue, "directory": str(other)} for issue in problems)
        result.update(other=str(other), otherTarget=other_target)
        rows = filtered(diff(files, after, args.top_level), args)
    elif trace or args.issues:
        rows = dependencies(files, target, args, result)
        if args.issues:
            rows = filtered(rows, args)
    else:
        rows = listing(files, args)
    rows = list(rows)
    if args.issues:
        counts = Counter(r["status"] for r in rows)
        findings = sum(counts[k] for k in ("duplicate", "missing", "mismatch", "conflict"))
        result["dependencyCheck"] = {"status": "findings" if findings else "unverified"
                                    if counts["unknown"] or issues or not target["loader"] else "clear",
                                    "counts": dict(counts), "metadataIssues": len(issues)}
    stop = args.offset + args.limit
    return {**result, "rows": rows[args.offset:stop], "total": len(rows),
            "nextOffset": stop if stop < len(rows) else None, "issues": issues,
            "coverage": "partial" if issues or not target["loader"] else "direct"}
