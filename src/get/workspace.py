"""Resolve on-disk identity from bytes and declarations, never fuzzy filenames."""

from __future__ import annotations

import concurrent.futures

from common import declarations
from common import instance
from common import network
from common import MAX_BATCH, MAX_JAR, Problem, file_hash, jar_name, require


def path_of(row):
    return row.get("folder", "mods") + "/" + jar_name(row["file"], row.get("folder", "mods"))


class Workspace:
    def __init__(self, root, target):
        self.root = root
        self.target = target
        self.files = instance.snapshot(root)
        self.hashes = {"sha512": self.files}
        self.local = {}
        self.notices = []
        self.memo = {}
        self.requested_bytes = 0
        self.by_name = {f.casefold(): f for f in self.files}
        for path in self.files:
            if not path.startswith("mods/"):
                continue
            try:
                desc = declarations.read(root / path, target)
            except Problem as e:
                self.notices.append({**e.detail, "file": path})
                continue
            if desc["format"] == "unknown":
                self.notices.append({"code": "opaque_existing_mod", "file": path})
            desc["active"] = declarations.active(path, desc, target)
            self.local[path] = desc

    def digests(self, algo):
        if algo not in self.hashes:
            self.hashes[algo] = {p: file_hash(self.root / p, algo) for p in self.files}
        return self.hashes[algo]

    def downloaded(self, item):
        key = item["digest"]
        if key not in self.memo:
            require(0 < item["size"] <= MAX_JAR, "invalid_file_size", file=item["file"])
            self.requested_bytes += item["size"]
            require(self.requested_bytes <= MAX_BATCH, "batch_size_limit", limit=MAX_BATCH)
            f = network.obtain(item)
            try:
                desc = declarations.read(f, self.target, resource=item.get("folder", "mods") != "mods")
            except Problem as err:
                err.detail["file"] = item["file"]
                raise
            self.memo[key] = (desc, item["digest"] if item["algorithm"] == "sha512" else file_hash(f))
        return self.memo[key]

    def prepare(self, item):
        name = path_of(item)
        folder = name.partition("/")[0] + "/"
        same = [
            p
            for p, h in self.digests(item["algorithm"]).items()
            if p.startswith(folder) and h == item["digest"]
        ]
        enabled = [p for p in same if not p.lower().endswith(".disabled")]
        record = {**item, "path": name}
        if enabled:
            require(len(enabled) == 1, "duplicate_local_files", files=enabled)
            path = enabled[0]
            return dict(
                record,
                path=path,
                action="keep",
                sha512=self.files[path],
                desc=self.local.get(path, {"ids": {}, "rules": [], "format": "existing"}),
            )
        require(
            not same, "disabled_by_instance", file=same[0] if same else None, project=item["project"]
        )
        require(name.casefold() not in self.by_name, "different_file_at_destination", file=name)
        require((name + ".disabled").casefold() not in self.by_name, "disabled_by_instance", file=name)
        desc, sha = self.downloaded(item)
        if desc.get("side") in ("client", "server"):
            require(desc["side"] == self.target["side"], "wrong_side", file=name, side=desc["side"])
        for path, local in self.local.items():
            if not local["active"] and not path.lower().endswith(".disabled"):
                continue
            overlap = sorted(desc["ids"].keys() & local["ids"].keys())
            if overlap:
                raise Problem(
                    "disabled_by_instance"
                    if path.lower().endswith(".disabled")
                    else "mod_id_already_present",
                    ids=overlap,
                    existing=path,
                    requested=name,
                    project=item["project"],
                )
        return dict(record, action="add", sha512=sha, desc=desc)

    def verify(self, rows, *, final=False):
        """Check new edges both ways. Do not block on unrelated, preexisting pack issues."""
        active = {
            path: desc for path, desc in self.local.items() if desc["active"]
        }
        touched = {r["path"] for r in rows}
        names, hashes = set(), set()
        notices = []
        for row in rows:
            path, sha, desc = row["path"], row["sha512"], row["desc"]
            require(path.casefold() not in names and sha not in hashes, "duplicate_artifact", file=path)
            names.add(path.casefold())
            hashes.add(sha)
            require(declarations.active(path, desc, self.target), "wrong_side", file=path, side=desc.get("side"))
            active[path] = {**desc, "active": True}
            if desc["format"] in ("unknown", "quilt-id-only"):
                notices.append({"code": "limited_metadata", "file": path})
        index = declarations.dependency_index(active, self.target)
        loader = self.target["loader"]
        loader_key = {"fabric": "fabricloader", "quilt": "quilt_loader"}.get(loader, loader)
        value = self.target["loaderVersion"]
        for key, entries in index.items():
            direct = [r.get("file", "target") for r in entries if not r.get("bundled")]
            if len(direct) > 1 and touched.intersection(direct):
                raise Problem("duplicate_mod_id", id=key, files=direct)
        for path, desc in active.items():
            for rule in desc["rules"]:
                key = rule["id"]
                entries = index.get(key, [])
                if path not in touched and not any(r.get("file") in touched for r in entries):
                    continue
                status = declarations.dependency_status(rule, entries)
                if status in ("ok", "absent"):
                    continue
                info = {"file": path, "requires": key, "range": rule["spec"]}
                if "rawRange" in rule:
                    info.update(rawRange=rule["rawRange"], rangeKind=rule["rangeKind"])
                if status == "missing":
                    if final:
                        notices.append({"code": "unresolved_mod_id", **info})
                    continue
                info.update(found=[r["version"] for r in entries],
                            providedBy=[r.get("file", "target") for r in entries])
                if status == "unknown":
                    if final:
                        notices.append({"code": "unverified_range", **info})
                    continue
                # A locked publication and the game's own declared range disagree.
                # The loader can apply an additional compatibility matrix. Do not
                # rewrite a pinned pack or infer a runtime failure from this alone.
                if (
                    key == "minecraft"
                    and not rule["breaks"]
                    and any(
                        fact["source"] == "--from" and self.target["mc"] in fact["minecraft"]
                        for fact in self.target["evidence"]
                    )
                ):
                    if final:
                        notices.append(
                            {
                                "code": "manifest_range_disagreement",
                                **info,
                                "loader": loader,
                                "loaderVersion": value,
                            }
                        )
                    continue
                if rule["breaks"]:
                    raise Problem("declared_incompatible", **info)
                raise Problem("version_constraint", **info)
        unknown = [n for n in notices if n.get("requires") == loader_key and n.get("found") == [None]]
        if unknown:
            notices = [n for n in notices if n not in unknown]
            notices.append(
                {
                    "code": "loader_version_unknown",
                    "loader": loader,
                    "ranges": sorted(set(str(n["range"]) for n in unknown)),
                    "hint": "--loader-version",
                }
            )
        return notices

    def prepare_locked(self, items):
        require(
            len(items) <= 2048 and sum(x["size"] for x in items) <= MAX_BATCH,
            "batch_size_limit",
            limit=MAX_BATCH,
        )
        # Parallel workers populate the content cache. Resolution order stays stable.
        todo = []
        for row in items:
            path_of(row)
            if row["digest"] not in self.digests(row["algorithm"]).values():
                todo.append(row)
        with concurrent.futures.ThreadPoolExecutor(max_workers=5) as pool:
            list(pool.map(network.obtain, todo))
        return [self.prepare(row) for row in items]
