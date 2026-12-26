"""Jointly resolve all requested projects and required dependencies before installing."""

from __future__ import annotations

import collections
import re

from common import declarations
from common import network
from get import providers
from common import Problem, require

# A bounded search reports that it ran out of work budget rather than inventing compatibility.
MAX_PROBES = 128


def constraints(roots, chosen):
    needs = collections.defaultdict(list)
    blocks = []
    for key, version in roots:
        needs[key].append(("request", version))
    for src, row in chosen.items():
        for edge in row["deps"]:
            dep = edge["key"]
            if edge["type"] == "required":
                require(dep, "unnamed_required_dependency", project=src, file=edge.get("name"))
                needs[dep].append((src, edge["pin"]))
            elif edge["type"] == "incompatible" and dep:
                blocks.append((src, dep, edge["pin"]))
    for key, reasons in needs.items():
        if key in chosen:
            for why, pin in reasons:
                if (
                    pin
                    and pin != chosen[key]["version"]
                    and not (why == "request" and pin == chosen[key]["number"])
                ):
                    raise Problem(
                        "conflicting_pins",
                        project=key,
                        requested=reasons,
                        selected=chosen[key]["version"],
                    )
        pins = {v for src, v in reasons if v and src != "request"}
        require(len(pins) <= 1, "conflicting_pins", project=key, requested=reasons)
    for src, key, pin in blocks:
        if key in chosen and (not pin or chosen[key]["version"] == pin):
            raise Problem("platform_incompatible", project=src, conflict=key, version=pin)
    return needs, blocks


def score_hints(choices, chosen):
    # The release label only changes probe order. The file's declaration decides.
    hints = []
    for row in chosen.values():
        for d in row["desc"]["rules"]:
            s = d["spec"]
            if not d["breaks"] and isinstance(s, str) and re.fullmatch(r"=?\d+\.\d+(?:\.\d+)+", s):
                if d["id"] not in ("minecraft", "java", "fabricloader", "forge", "neoforge"):
                    hints.append(re.compile(r"(?<![\d.])" + re.escape(s.lstrip("=")) + r"(?![\d.])"))
    if hints:
        choices.sort(key=lambda c: not any(h.search(c["number"]) for h in hints))


class Solver:
    def __init__(self, workspace, channel, locked=None):
        self.ws = workspace
        self.target = workspace.target
        self.channel = channel
        self.projects = {}
        self.pool = {}
        self.probes = 0
        self.rejections = []
        self.locked = locked
        self.looked_at = set()

    def catalog(self, key):
        if key not in self.projects:
            self.projects[key] = providers.identity(*key.split(":", 1))
        meta = self.projects[key]
        require(meta["key"] == key, "unexpected_project_id")
        if key not in self.pool:
            if self.locked and key.startswith("cf:") and key in self.locked:
                # A manifest pins a file, even if it predates the platform's recent release pages.
                pinned = self.locked[key]
                item = providers.curse_file(key[3:], pinned["version"])
                folder = providers.FOLDERS.get(meta["kind"])
                require(folder, "unsupported_project_type", project=key)
                require(folder == "mods" or self.target["side"] != "server", "wrong_side", project=key)
                item.update(folder=folder)
                pinned.update(item)
                self.pool[key] = [item]
            else:
                self.pool[key] = providers.candidates(meta, self.target)
        return self.pool[key]

    def options(self, key, reasons, chosen):
        if self.locked is not None:
            require(
                key in self.locked, "not_in_manifest", project=key, requiredBy=[r[0] for r in reasons]
            )
        catalog = self.catalog(key)
        viable = list(catalog)
        if self.locked is not None:
            entry = self.locked[key]
            viable = [
                {**c, "file": entry["file"], "folder": entry["folder"], "url": entry["url"]}
                for c in viable
                if c["digest"] == entry["digest"] and c["size"] == entry["size"]
            ]
            require(viable, "locked_release_not_available", project=key, file=entry["file"])
        pinned = any(v is not None for _, v in reasons)
        for source, pin in reasons:
            if not pin:
                continue
            exact = [c for c in catalog if c["version"] == pin]
            if not exact and source == "request":
                exact = [c for c in catalog if c["number"] == pin]
            require(
                len(exact) <= 1,
                "ambiguous_version",
                project=key,
                version=pin,
                choices=[key + "@" + v["version"] for v in exact],
            )
            require(
                exact,
                "version_not_available",
                project=key,
                requested=pin,
                mc=self.target["mc"],
                loader=self.target["loader"],
                choices=[key + "@" + v["version"] for v in catalog[:4]],
            )
            viable = [c for c in viable if c["version"] == exact[0]["version"]]
        require(
            viable or not pinned,
            "conflicting_pins",
            project=key,
            requested=reasons,
            locked=self.locked[key]["version"] if self.locked else None,
        )
        require(
            catalog,
            "no_compatible_release",
            project=key,
            mc=self.target["mc"],
            loader=self.target["loader"],
        )
        # Prefer a byte-identical installed version even when the filename was changed.
        installed = [c for c in catalog if c["digest"] in self.ws.digests(c["algorithm"]).values()]
        if installed:
            viable = [c for c in viable if any(c["digest"] == i["digest"] for i in installed)]
            require(
                viable,
                "installed_version_conflict",
                project=key,
                requested=reasons,
                existing=[v["version"] for v in installed],
            )
        elif not pinned and self.locked is None:
            viable = [
                c
                for c in viable
                if c["channel"] in providers.CHANNELS[: providers.CHANNELS.index(self.channel) + 1]
            ]
            require(
                viable,
                "choose_channel",
                project=key,
                choices=[
                    {"spec": key + "@" + v["version"], "channel": v["channel"]} for v in catalog[:5]
                ],
            )
            score_hints(viable, chosen)
        return viable

    def visit(self, roots, chosen):
        needs, blocks = constraints(roots, chosen)
        remaining = [k for k in needs if k not in chosen]
        if not remaining:
            for src, key, pin in blocks:
                for candidate in self.catalog(key):
                    if (not pin or candidate["version"] == pin) and any(
                        not p.endswith(".disabled") and v == candidate["digest"]
                        for p, v in self.ws.digests(candidate["algorithm"]).items()
                    ):
                        raise Problem(
                            "platform_incompatible",
                            project=src,
                            conflict=key,
                            version=candidate["version"],
                        )
            return chosen, needs
        require(len(chosen) < 100, "too_many_dependencies")
        key = min(
            remaining,
            key=lambda k: (
                not any(pin for _, pin in needs[k]),
                not any(s == "request" for s, _ in needs[k]),
                k,
            ),
        )
        options = self.options(key, needs[key], chosen)
        first = None
        for choice in options:
            self.probes += 1
            require(
                self.probes <= MAX_PROBES,
                "resolution_budget",
                project=key,
                hint="Pin an exact version to narrow the search.",
                example=self.rejections[:1],
            )
            try:
                row = self.ws.prepare(choice)
                row["slug"] = self.projects[key]["slug"]
                updated = {**chosen, key: row}
                self.ws.verify(list(updated.values()))
                return self.visit(roots, updated)
            except Problem as err:
                # Retrying a different version will not fix a transport failure or an unsafe path.
                if err.detail["code"] not in {
                    "version_constraint",
                    "declared_incompatible",
                    "platform_incompatible",
                    "conflicting_pins",
                    "installed_version_conflict",
                    "version_not_available",
                    "no_compatible_release",
                    "wrong_side",
                    "duplicate_mod_id",
                }:
                    raise
                first = first or err
                if len(self.rejections) < 6:
                    self.rejections.append({"spec": key + "@" + choice["version"], **err.detail})
        raise first or Problem("no_compatible_release", project=key)

    def provider(self, chosen, missing):
        """Rank probes by filename, accept only a verified ID from a declared JAR."""
        key = missing["requires"]
        words = re.findall(r"[a-z]+", key.lower())
        if not words:
            return None
        candidates = []
        for project, item in self.locked.items():
            if project in chosen or item.get("folder") != "mods":
                continue
            parts = re.findall(r"[a-z]+", item["file"].lower())
            cached = network.object_path(item["algorithm"], item["digest"]).is_file()
            if not parts or (not cached and words[0] != parts[0]):
                continue
            rank = (parts[0] == words[0], len(set(words).intersection(parts)))
            candidates.append((rank, project, item, cached))
        hits = []
        for rank, project, item, cached in sorted(candidates, reverse=True):
            if hits and rank < hits[0][0]:
                break
            # Bound exploratory downloads when an archive contains hundreds of unrelated files.
            if not cached and (network.OFFLINE or len(self.looked_at) >= 6):
                continue
            if not cached:
                self.looked_at.add(project)
            desc, _ = self.ws.downloaded(item)
            ids = {**desc.get("bundled", {}), **desc["ids"]}
            if (key in ids and declarations.active(item["file"], desc, self.target)
                    and missing.get("rangeKind") != "unrecognized"
                    and declarations.matches(ids[key], missing["range"]) is True):
                hits.append((rank, project))
        if len(hits) > 1:
            raise Problem("choose_provider", requires=key, choices=[project for _, project in hits])
        return hits[0][1] if hits else None

    def existing_providers(self, chosen):
        """Retain a dependency edge when the previous install already satisfied it."""
        supplied = {
            name
            for row in chosen.values()
            for kind in ("ids", "bundled")
            for name in row["desc"].get(kind, {})
        }
        locked = {item["digest"]: k for k, item in self.locked.items() if k not in chosen and "digest" in item}
        for row in chosen.values():
            for rule in row["desc"]["rules"]:
                key = rule["id"]
                if rule["breaks"] or key in supplied:
                    continue
                matches = []
                for path, desc in self.ws.local.items():
                    if not desc["active"]:
                        continue
                    project = locked.get(self.ws.files[path])
                    if not project:
                        continue
                    value = desc["ids"].get(key) or desc.get("bundled", {}).get(key)
                    if value and declarations.dependency_status(rule, [{"version": value}]) == "ok":
                        matches.append(project)
                if len(matches) == 1:
                    yield matches[0], {"requires": key, "file": row["path"], "range": rule["spec"]}

    def solve(self, specs):
        roots = []
        for spec in specs:
            if self.locked is not None:
                matches = [
                    k
                    for k, v in self.locked.items()
                    if "file" in v and spec in (v["file"], v["folder"] + "/" + v["file"])
                ]
                require(len(matches) <= 1, "ambiguous_selector", choices=matches)
                if matches:
                    spec = matches[0]
            if self.locked and all(key.startswith("cf:") for key in self.locked) and ":" not in spec:
                spec = "cf:" + spec
            src, name, pin = providers.parse_spec(spec)
            meta = providers.resolve_name(src, name, self.target)
            self.projects[meta["key"]] = meta
            roots.append((meta["key"], pin))
        inferred = {}
        while True:
            chosen, needs = self.visit(roots, {})
            if self.locked is None:
                break
            missing = [
                n
                for n in self.ws.verify(list(chosen.values()), final=True)
                if n["code"] == "unresolved_mod_id"
            ]
            needed = list(self.existing_providers(chosen))
            needed.extend((self.provider(chosen, rule), rule) for rule in missing)
            for key, rule in needed:
                if key and key not in inferred:
                    inferred[key] = rule
                    roots.append((key, None))
                    break
            else:
                break
        skipped = []
        for key, row in chosen.items():
            row["why"] = sorted({s for s, _ in needs[key]})
            if key in inferred:
                row["supplies"] = inferred[key]["requires"]
                row["requestedByFile"] = inferred[key]["file"]
                row["why"].remove("request")
                row["why"].append("provides:" + row["supplies"])
            if self.locked is not None:
                row["why"].append("manifest")
            for edge in row["deps"]:
                if edge["type"] in ("optional", "embedded") and edge["key"] not in chosen:
                    skipped.append(
                        {"reason": edge["type"], "by": key, "project": edge["key"] or edge.get("name")}
                    )
        return list(chosen.values()), skipped
