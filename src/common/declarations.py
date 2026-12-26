"""Read published declarations without importing, modifying or executing game code."""

from __future__ import annotations

from collections import defaultdict
import io
import json
import re
import zipfile

import tomllib
from common import Problem, require

MAX_DESCRIPTOR = 2 * 1024 * 1024
MAX_NESTED_BYTES = 64 * 1024 * 1024
MAX_NESTED_COUNT = 512
MAX_DEPTH = 3
JARJAR = "META-INF/jarjar/metadata.json"
FORGE = "META-INF/mods.toml"
NEOFORGE = "META-INF/neoforge.mods.toml"
READ_ERRORS = (zipfile.BadZipFile, RuntimeError, RecursionError, ValueError, TypeError, KeyError,
               AttributeError, UnicodeError, IndexError, NotImplementedError, EOFError, OSError)


def number(text):
    if not isinstance(text, str):
        return None
    text = text.split("+", 1)[0]
    if not re.fullmatch(r"\d{1,9}(?:\.\d{1,9}){0,4}", text):
        return None
    parts = list(map(int, text.split(".")))
    return tuple(parts + [0] * (5 - len(parts)))


def matches(version, spec):
    """Return None for unhandled constraints, never silently turn them into a match."""
    if isinstance(spec, list):
        options = [matches(version, part) for part in spec]
        return True if True in options else None if None in options or not options else False
    if not isinstance(spec, str) or not spec.strip():
        return None
    spec = spec.strip()
    if spec in ("*", "x", "X", "(,)"):
        return True
    if version == spec or version == spec.removeprefix("="):
        return True
    value = number(version)
    if spec.startswith(("(", "[")):
        if not spec.endswith(("]", ")")):
            return None
        # A union such as [46,47.1.3],[47.1.43,) has disjoint alternatives.
        intervals = re.split(r"(?<=[\])])\s*,\s*(?=[\[(])", spec)
        if len(intervals) > 1:
            return matches(version, intervals)
        parts = spec[1:-1].split(",")
        if len(parts) == 1 and spec.startswith("[") and spec.endswith("]"):
            return matches(version, parts[0].strip())
        if len(parts) != 2:
            return None
        lower, upper = [p.strip() for p in parts]
        spec = " ".join(
            [
                ((">=" if spec[0] == "[" else ">") + lower) if lower else "",
                (("<=" if spec[-1] == "]" else "<") + upper) if upper else "",
            ]
        )
    if value is None and not isinstance(version, str):
        return None
    checks = []
    for expr in spec.split():
        endpoint = re.fullmatch(r"(>=|<=|>|<|=)(.+)", expr)
        if endpoint and endpoint[2] == version:
            checks.append("=" in endpoint[1])
            continue
        # Compare matching numeric segments after a common dotted game version.
        series = re.fullmatch(r"(>=|<=|>|<|=)?(\d+(?:\.\d+)+)-(\d+(?:\.\d+)*)(-[A-Za-z][\w.-]*)?", expr)
        installed = re.fullmatch(r"(\d+(?:\.\d+)+)-(\d+(?:\.\d+)*)(-[A-Za-z][\w.-]*)?", version)
        if series and installed and series[2] == installed[1] and series[4] == installed[3]:
            outcome = matches(installed[2], (series[1] or "=") + series[3])
            if outcome is None:
                return None
            checks.append(outcome)
            continue
        # Different numeric cores sort independently of a release qualifier.
        bounded = re.fullmatch(r"(>=|<=|>|<)(\d+(?:\.\d+)*)(?:-[a-zA-Z][\w.-]*)?", expr)
        labelled = re.fullmatch(r"(\d+(?:\.\d+)*)(?:-[a-zA-Z][\w.-]*)?", version)
        if bounded and labelled:
            a, b = number(labelled[1]), number(bounded[2])
            if a and b and a != b:
                checks.append(a > b if bounded[1].startswith(">") else a < b)
                continue
        # Same qualifier and numeric parts on both sides, e.g. two "-build.N" releases.
        # Never infer the ordering between alpha, beta, release or dissimilar qualifiers.
        qualified = re.fullmatch(r"(>=|<=|>|<|=)?(\d+(?:\.\d+)*)(-[a-zA-Z]+\.?)(\d{1,9})", expr)
        actual = re.fullmatch(r"(\d+(?:\.\d+)*)(-[a-zA-Z]+\.?)(\d{1,9})", version)
        if (
            qualified
            and actual
            and qualified[3] == actual[2]
            and number(qualified[2])
            and number(actual[1])
        ):
            left = (*number(actual[1]), int(actual[3]))
            right = (*number(qualified[2]), int(qualified[4]))
            checks.append(
                {
                    None: left == right,
                    "=": left == right,
                    ">": left > right,
                    ">=": left >= right,
                    "<": left < right,
                    "<=": left <= right,
                }[qualified[1]]
            )
            continue
        if value is None:
            return None
        op = re.fullmatch(r"(>=|<=|>|<|=|~|\^)?([0-9xX.*]+-?(?:\+[\w.-]+)?)", expr)
        if not op:
            return None
        symbol, other = op.groups()
        if other.lower().endswith((".x", ".*")) and symbol in (None, "="):
            prefix = other[:-2]
            n = len(prefix.split("."))
            if number(prefix) is None:
                return None
            checks.append(number(prefix)[:n] == value[:n])
            continue
        # A trailing dash denotes the earliest prerelease of this numeric version.
        early = other.endswith("-")
        rhs = number(other.removesuffix("-"))
        if rhs is None:
            return None
        if symbol in ("~", "^"):
            fields = len(other.split("."))
            i = (
                min(1, fields - 1)
                if symbol == "~"
                else next((i for i, e in enumerate(rhs) if e), fields - 1)
            )
            checks.append(value >= rhs and value[: i + 1] == rhs[: i + 1])
        else:
            comparison = 1 if value > rhs or (early and value == rhs) else -1 if value < rhs else 0
            checks.append(
                {
                    None: comparison == 0,
                    "=": comparison == 0,
                    ">": comparison > 0,
                    ">=": comparison >= 0,
                    "<": comparison < 0,
                    "<=": comparison <= 0,
                }[symbol]
            )
    return all(checks) if checks else None


def read_file(z, name, limit=MAX_DESCRIPTOR):
    item = z.getinfo(name)
    require(item.file_size <= limit, "metadata_too_large", entry=name)
    return z.read(item)


def metadata_issue(exc, entry=None):
    issue = {"code": "unreadable_metadata", "error": type(exc).__name__}
    if entry:
        issue["via"] = entry
    if isinstance(exc, json.JSONDecodeError):
        issue.update(message=exc.msg, line=exc.lineno, column=exc.colno)
    elif isinstance(exc, (tomllib.TOMLDecodeError, UnicodeDecodeError)):
        issue.update(message=str(exc))
    return issue


def local_json(raw, entry, issues):
    """Allow literal newlines in strings only for read-only inventory, with evidence."""
    try:
        return json.loads(raw)
    except json.JSONDecodeError as exc:
        if "Invalid control character" not in exc.msg:
            raise
        parsed = json.loads(raw, strict=False)
        # Do not accept NULs or other control characters.
        if re.search(r"[\x00-\x08\x0b\x0c\x0e-\x1f]", exc.doc):
            raise
        issues.append({**metadata_issue(exc, entry), "code": "nonstandard_json", "recovered": True})
        return parsed


def fabric(obj, *, details=False):
    key = obj["id"]
    aliases = [k for k in obj.get("provides", []) if isinstance(k, str)]
    rules = []
    for field in ("depends", "breaks"):
        for dep, spec in obj.get(field, {}).items():
            if dep != "java":
                rules.append({"from": key, "id": dep, "spec": spec, "breaks": field == "breaks"})
    ids = {name: obj.get("version") for name in [key, *aliases]}
    extra = {"aliases": aliases}
    if details:
        extra.update({"names": {key: obj.get("name")},
                 "optional": [{"from": key, "id": dep, "spec": spec, "kind": field}
                              for field in ("recommends", "suggests", "conflicts")
                              for dep, spec in obj.get(field, {}).items()]})
    return {
        **extra,
        "ids": ids,
        "rules": rules,
        "side": obj.get("environment", "*"),
        "format": "fabric.mod.json",
    }


def forge(z, path, side, issues, *, details=False):
    doc = tomllib.loads(read_file(z, path).decode("utf-8-sig"))
    version = None
    if "META-INF/MANIFEST.MF" in z.namelist():
        manifest = read_file(z, "META-INF/MANIFEST.MF").decode(errors="replace")
        value = re.search(r"(?im)^Implementation-Version:[ \t]*(.+?)\r?$", manifest)
        if value:
            version = value[1]
    ids, rules, optional = {}, [], []
    dependencies = doc.get("dependencies", {})
    if not isinstance(dependencies, dict):
        # [[dependencies]] has no declaring ID. Keep evidence without inventing an owner.
        entries = dependencies if isinstance(dependencies, list) else []
        issues.append({"code":"incomplete_dependencies", "entry":path, "reason":"unscoped_dependencies",
                       "declared":[{k:r[k] for k in ("modId","versionRange","mandatory","type","side") if k in r}
                                   for r in entries[:32] if isinstance(r,dict)], "total":len(entries)})
        dependencies = {}
    for mod in doc.get("mods", []):
        key = mod["modId"]
        num = mod.get("version")
        ids[key] = version if num == "$" + "{file.jarVersion}" else num
        for d in dependencies.get(key, []):
            relation = d.get("type", "required" if d.get("mandatory", True) else "optional")
            if d.get("side", "BOTH").lower() not in (
                "both",
                side,
            ):
                continue
            raw_range = d.get("versionRange") or "*"
            spec = raw_range
            if version and "$" + "{file.jarVersion}" in raw_range:
                spec = raw_range.replace("$" + "{file.jarVersion}", version)
            info = {"rawRange": raw_range, "rangeKind": "substitution"} if spec != raw_range else {}
            # Preserve the author's notation even where the installer checks no Maven interval.
            if spec[0] not in "[(" and spec != "*":
                spec = "*"
                info = {"rawRange": raw_range, "rangeKind": "unrecognized"
                        if re.search(r"[<>~=^| ]", raw_range) else "recommendation"}
            edge = {"from": key, "id": d["modId"], "spec": spec, **info}
            if relation not in ("required", "incompatible"):
                if details:
                    optional.append({**edge, "kind": relation})
                continue
            rules.append({**edge, "breaks": relation == "incompatible"})
    extra = {}
    if details:
        extra = {"names": {m["modId"]: m.get("displayName") for m in doc.get("mods", [])},
                 "optional": optional}
    return {"ids": ids, "rules": rules, "format": path, **extra}


def read(path, target, *, resource=False, details=False):
    loader = target["loader"]
    # NeoForge also uses mods.toml on older releases. Forge ignores NeoForge's descriptor.
    descriptors = (FORGE,) if loader == "forge" else (NEOFORGE, FORGE)
    budget, remaining = MAX_NESTED_BYTES, MAX_NESTED_COUNT
    issues = []

    def scan(z, depth=0, via="", family=None):
        nonlocal budget, remaining
        names = set(z.namelist())
        jars = []
        result = {"ids": {}, "rules": [], "format": "unknown"}
        if family is None and "quilt.mod.json" in names and (loader == "quilt" or loader is None and details):
            mod = json.loads(read_file(z, "quilt.mod.json"))["quilt_loader"]
            return {"ids": {mod["id"]: mod["version"]}, "rules": [], "format": "quilt-id-only",
                    "names": {mod["id"]: mod.get("metadata", {}).get("name")}}
        if (family in (None, "fabric") and loader in ("fabric", "quilt", None)
                and "fabric.mod.json" in names):
            family = "fabric"
            raw = read_file(z, "fabric.mod.json")
            obj = local_json(raw, via + "fabric.mod.json", issues) if details else json.loads(raw)
            result = fabric(obj, details=details and not depth)
            if depth and result["side"] not in ("*", target["side"]):
                return {"ids": {}, "rules": [], "format": "other-side"}
            jars = [jar["file"] for jar in obj.get("jars", [])]
        elif family in (None, "forge") and loader in ("forge", "neoforge", None):
            family = "forge"
            descriptor = next((name for name in descriptors if name in names), None)
            if descriptor:
                result = forge(z, descriptor, target["side"], issues, details=details and not depth)
            if JARJAR in names:
                if not descriptor:
                    result["format"] = JARJAR
                try:
                    jars = [jar["path"] for jar in json.loads(read_file(z, JARJAR)).get("jars", [])]
                except (Problem, *READ_ERRORS) as exc:
                    if not details:
                        raise
                    issues.append({**metadata_issue(exc, via + JARJAR), "code": "incomplete_bundle"})
        if details and not depth and loader and result["format"] == "unknown":
            found = sorted(names & {"fabric.mod.json", "quilt.mod.json", FORGE, NEOFORGE})
            if found:
                result.update(format="other-loader", descriptors=found)
        if not jars:
            return result
        bundled, paths = {}, {}
        for name in jars:
            try:
                require(depth < MAX_DEPTH and remaining > 0, "nested_archive_limit")
                remaining -= 1
                require(isinstance(name, str) and name in names, "missing_nested_jar")
                blob = read_file(z, name, budget)
                budget -= len(blob)
                with zipfile.ZipFile(io.BytesIO(blob)) as nested:
                    sub = scan(nested, depth + 1, via + name + "!/", family)
                for key, value in {**sub.get("bundled", {}), **sub["ids"]}.items():
                    if key in bundled and bundled[key] != value:
                        value = None
                    bundled[key] = value
                    if details:
                        paths[key] = sub.get("bundlePaths", {}).get(key, via + name)
            except (Problem, *READ_ERRORS) as exc:
                if not details:
                    raise
                reason = exc.detail["code"] if isinstance(exc, Problem) else type(exc).__name__
                issues.append({"code": "incomplete_bundle", "via": via + str(name), "reason": reason})
                if reason == "nested_archive_limit":
                    break
        result["bundled"] = bundled
        if details and paths:
            result["bundlePaths"] = paths
        return result

    try:
        with zipfile.ZipFile(path) as z:
            if resource:
                return {"ids": {}, "rules": [], "format": "zip"}
            result = scan(z)
            if issues:
                result["issues"] = issues
            return result
    except READ_ERRORS as exc:
        raise Problem(**metadata_issue(exc)) from None


def active(path, desc, target):
    return not path.lower().endswith(".disabled") and desc.get("side") in (None, "*", target["side"])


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
                                    "via": desc.get("bundlePaths", {}).get(key)})
    return {**nested, **ids}


def dependency_index(files, target):
    """Resolve enabled, direct providers first, then embedded ones and the runtime."""
    index = providers(files)
    index.setdefault("minecraft", []).append({"version": target["mc"]})
    loader = target["loader"]
    if loader:
        key = {"fabric": "fabricloader", "quilt": "quilt_loader"}.get(loader, loader)
        index.setdefault(key, []).append({"version": target["loaderVersion"]})
    return index


def dependency_status(rule, entries, *, incomplete=False):
    kind = rule.get("kind", "incompatible" if rule.get("breaks") else "required")
    if not entries:
        if incomplete:
            return "unknown"
        return "missing" if kind == "required" else "absent"
    if rule.get("rangeKind") == "unrecognized":
        return "unknown"
    states = {matches(row["version"], rule["spec"]) for row in entries}
    if None in states or len(states) != 1:
        return "unknown"
    if kind in ("incompatible", "conflicts"):
        return "conflict" if True in states else "ok"
    return "ok" if True in states else "mismatch"


def affected_issues(active_files, target, touched):
    """Check both directions, leaving unrelated pre-existing issues out of an install."""
    index = dependency_index(active_files, target)
    for key, entries in index.items():
        direct = [r.get("file", "target") for r in entries if not r.get("bundled")]
        if len(direct) > 1 and touched.intersection(direct):
            raise Problem("duplicate_mod_id", id=key, files=direct)
    for path, desc in active_files.items():
        for rule in desc["rules"]:
            key = rule["id"]
            entries = index.get(key, [])
            if path not in touched and not any(r.get("file") in touched for r in entries):
                continue
            status = dependency_status(rule, entries)
            if status in ("ok", "absent"):
                continue
            info = {"file": path, "requires": key, "range": rule["spec"]}
            if "rawRange" in rule:
                info.update(rawRange=rule["rawRange"], rangeKind=rule["rangeKind"])
            if entries:
                info.update(found=[r["version"] for r in entries],
                            providedBy=[r.get("file", "target") for r in entries])
            yield status, rule, info
