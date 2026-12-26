"""Run-scoped, redacted evidence. Keep exception bodies and their source lines together."""
from __future__ import annotations

import hashlib
import re
from pathlib import Path

from common import Problem, atomic, cache_root, canonical, fingerprint, read_json, require
from env import jvm

ERROR = re.compile(
    r"(?i)\b(?:error|fatal|severe|exception|traceback|panic|caused by|suppressed|failed to|"
    r"could not (?:find|load|initialize)|unable to|crash report|failure message)\b|"
    r"\b[\w.$]+(?:Exception|Error)\b|(?:^|\s)at [\w.$/]+\([^)]*\)"
)
HEADER = re.compile(
    r"^(?:\[[^]\n]{1,64}]\s*){0,2}(?:\[[^]\n]{0,128}/(?:INFO|WARN|DEBUG|TRACE|ERROR|FATAL)]"
    r"|\[(?:INFO|WARN|DEBUG|TRACE|ERROR|FATAL)]|(?:INFO|WARN|DEBUG|TRACE|ERROR|FATAL)\b)"
)
# Oversize evidence is returned as a private complete file, never a clipped stack.
INLINE = 2 * 1024 * 1024


def clean(text, secrets=()):
    for value in secrets:
        text = text.replace(value, "<redacted>")
    return jvm.redact(text)


def capture(stdout, stderr):
    return {key: clean(value.decode("utf-8", "replace")) for key, value in
            (("stdout", stdout), ("stderr", stderr)) if value}


def candidates(root):
    for pattern in ("logs/*.log", "logs/*/*.log", "crash-reports/*.txt", "hs_err_pid*.log"):
        for path in sorted(root.glob(pattern)):
            if any((root / parent).is_symlink() for parent in path.relative_to(root).parents):
                continue
            if not path.is_symlink() and path.is_file():
                yield path.relative_to(root).as_posix(), path


def snapshot(root):
    """Use file identity and a boundary sample to distinguish append from restart/truncate."""
    before = {}
    for name, path in candidates(root):
        try:
            stat = path.stat()
            with path.open("rb") as f:
                f.seek(max(0, stat.st_size - 4096))
                before[name] = [stat.st_dev, stat.st_ino, stat.st_mtime_ns, stat.st_size,
                                hashlib.sha256(f.read(4096)).hexdigest()]
        except OSError:
            continue
    return before


def changed(root, before):
    for name, path in candidates(root):
        old = before.get(name)
        offset = 0
        if old:
            dev, ino, modified, size, digest = old
            st = path.stat()
            if (dev, ino) == (st.st_dev, st.st_ino) and size <= st.st_size:
                if (modified, size) == (st.st_mtime_ns, st.st_size):
                    continue
                with path.open("rb") as f:
                    f.seek(max(0, size - 4096))
                    if hashlib.sha256(f.read(min(size, 4096))).hexdigest() == digest:
                        offset = size
        yield name, path, offset


def live(root, box):
    for key in ("stdout", "stderr"):
        file = box / (key + ".log")
        if file.is_file() and not file.is_symlink():
            yield key, file, 0
    before = box / "before.json"
    if before.is_file():
        yield from changed(root, read_json(before))


def finish(root, box, state, secrets):
    """Freeze run-specific evidence before another launch can rotate the instance logs."""
    sources, issues = {}, []
    try:
        for name, path, offset in live(root, box):
            dest = box / (fingerprint(name) + ".txt")
            try:
                with path.open("rb") as source, dest.open("xb") as out:
                    source.seek(offset)
                    for line in source:
                        out.write(clean(line.decode("utf-8", "replace"), secrets).encode())
                sources[name] = {"path": dest.name, "offset": offset}
            except OSError as exc:
                issues.append({"source": name, "code": "read_failed", "errno": exc.errno})
    except (OSError, Problem) as exc:
        issues.append({"code": "snapshot_failed", "message": str(exc)})
    atomic(box / "result.json", canonical({"state": state, "sources": sources, "issues": issues}))


def blocks(text, full):
    if not text:
        return []
    if full:
        return [{"line": 1, "text": text}]
    result, group, start = [], [], 1
    for number, line in enumerate(text.splitlines(keepends=True), 1):
        if HEADER.search(line):
            if group:
                result.append({"line": start, "text": "".join(group)})
            group = []
        if group or ERROR.search(line):
            if not group:
                start = number
            group.append(line)
    if group:
        result.append({"line": start, "text": "".join(group)})
    return result


def report(root, box=None, *, full=False, select=None, failed=False):
    issues, rows = [], []
    saved = box / "result.json" if box else None
    frozen = bool(saved and saved.is_file())
    if frozen:
        data = read_json(saved)
        sources = [(k, box / v["path"], 0, v["offset"]) for k, v in data["sources"].items()]
        issues.extend(data["issues"])
    elif box:
        sources = [(k, p, off, off) for k, p, off in live(root, box)]
    else:
        sources = [(k, p, 0, 0) for k, p in candidates(root)]
        # Unmanaged reports do not imply that different logs came from the same run.
        if not select:
            latest = {}
            for k, p, _, _ in sources:
                if k.startswith(("crash-reports/", "hs_err_pid")):
                    group = k.startswith("hs_err_pid")
                    if group not in latest or p.stat().st_mtime_ns > latest[group][1]:
                        latest[group] = (k, p.stat().st_mtime_ns)
            sources = [v for v in sources if not v[0].startswith(("crash-reports/", "hs_err_pid"))
                       or v[0] in {item[0] for item in latest.values()}]
    if select:
        require(any(k == select for k, *_ in sources), "unknown_diagnostic_source",
                available=[k for k, *_ in sources])
    budget = INLINE
    for name, path, skip, offset in sources:
        if select and name != select:
            continue
        try:
            with path.open("rb") as f:
                f.seek(skip)
                text = f.read().decode("utf-8", "replace")
            if not frozen:
                text = clean(text)
        except OSError as exc:
            issues.append({"source": name, "code": "read_failed", "errno": exc.errno})
            continue
        entire = full or name == "stderr" or name.startswith(("crash-reports/", "hs_err_pid"))
        parts = blocks(text, entire)
        if failed and name == "stdout" and not parts and text:
            parts = blocks(text, True)
        row = {"source": name, "startByte": offset, "lines": len(text.splitlines()),
               "blocks": parts}
        size = len(canonical(parts))
        if size > budget:
            raw = text.encode("utf-8")
            dest = cache_root() / "diagnostics" / (hashlib.sha256(raw).hexdigest() + ".txt")
            atomic(dest, raw)
            del row["blocks"]
            row.update(file=str(dest), bytes=len(raw), inline=False)
        else:
            budget -= size
        rows.append(row)
    return {"scope": "run" if box else "local-files", "mode": "full" if full else "errors",
            "sources": rows, "issues": issues, "complete": not issues and bool(rows)}
