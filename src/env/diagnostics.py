"""Run-scoped, redacted evidence. Keep exception bodies and their source lines together."""
from __future__ import annotations

import hashlib
import re
import os
import shutil
import tempfile
import time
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
STAMP = re.compile(r"^\[\d{2}:\d{2}:\d{2}(?:[.,]\d{1,9})?]")
# Oversize evidence is returned as a private complete file, never a clipped stack.
INLINE = 2 * 1024 * 1024


def clean(text, secrets=()):
    for value in secrets:
        if value:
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


def prefix_digest(stream, size):
    """Only discard old bytes when the entire prefix is unchanged."""
    digest = hashlib.sha256()
    while size:
        chunk = stream.read(min(size, 1024 * 1024))
        if not chunk:
            return None
        digest.update(chunk)
        size -= len(chunk)
    return digest.hexdigest()


def snapshot(root):
    before = {}
    for name, path in candidates(root):
        # Preserve the fact that the file existed even if it was unreadable.
        before[name] = None
        try:
            with path.open("rb") as f:
                stat = os.fstat(f.fileno())
                digest = prefix_digest(f, stat.st_size)
                if digest:
                    before[name] = [stat.st_dev, stat.st_ino, stat.st_mtime_ns, stat.st_size, digest]
        except OSError:
            continue
    return before


def changed(root, before):
    for name, path in candidates(root):
        old = before.get(name)
        offset = 0
        if old:
            dev, ino, modified, size, digest = old
            try:
                with path.open("rb") as f:
                    st = os.fstat(f.fileno())
                    if (dev, ino) == (st.st_dev, st.st_ino) and size <= st.st_size:
                        if prefix_digest(f, size) == digest:
                            if (modified, size) == (st.st_mtime_ns, st.st_size):
                                continue
                            if size < st.st_size:
                                offset = size
            except OSError:
                # Attempt a full read in the per-source error handler below.
                pass
        uncertain = name in before and offset == 0 and (not old or old[3] > 0)
        yield name, path, offset, uncertain


def live(root, box):
    for key in ("stdout", "stderr"):
        file = box / (key + ".log")
        if file.is_file() and not file.is_symlink():
            yield key, file, 0, False
    before = box / "before.json"
    if before.is_file():
        yield from changed(root, read_json(before))


def finish(root, box, state, secrets):
    """Freeze run-specific evidence before another launch can rotate the instance logs."""
    sources, issues = {}, []
    heartbeat = time.monotonic()
    try:
        for name, path, offset, uncertain in live(root, box):
            dest = box / (fingerprint(name) + ".txt")
            try:
                with path.open("rb") as source, dest.open("xb") as out:
                    source.seek(offset)
                    for line in source:
                        if time.monotonic() - heartbeat >= 2:
                            os.utime(box.parent / "state.json")
                            heartbeat = time.monotonic()
                        out.write(clean(line.decode("utf-8", "replace"), secrets).encode())
                sources[name] = {"path": dest.name, "offset": offset}
                if uncertain:
                    sources[name]["mayIncludeEarlier"] = True
            except OSError as exc:
                issues.append({"source": name, "code": "read_failed", "errno": exc.errno})
    except (OSError, Problem) as exc:
        issues.append({"code": "snapshot_failed", "message": str(exc)})
    atomic(box / "result.json", canonical({"state": state, "sources": sources, "issues": issues}))


def spill(stream):
    folder = cache_root() / "diagnostics"
    folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    stream.seek(0)
    digest = hashlib.file_digest(stream, "sha256").hexdigest()
    dest = folder / (digest + ".txt")
    stream.seek(0)
    with tempfile.NamedTemporaryFile(dir=folder, delete=False) as out:
        try:
            shutil.copyfileobj(stream, out)
            out.close()
            os.replace(out.name, dest)
        finally:
            Path(out.name).unlink(missing_ok=True)
    return dest


def collapse(parts):
    """Retain every location and literal timestamp. Never normalize message or stack text."""
    unique = {}
    for block in parts:
        text = block["text"]
        match = STAMP.match(text)
        stamp = match[0] if match else ""
        key = (bool(stamp), text[len(stamp):])
        first = unique.setdefault(key, block)
        if first is not block:
            first.setdefault("repeats", []).append([block["line"], stamp])
    return list(unique.values())


def evidence(name, path, skip, offset, budget, *, full, failed, frozen):
    """Keep just the selected blocks in memory and stream large redacted files."""
    entire = full or name == "stderr" or name.startswith(("crash-reports/", "hs_err_pid"))
    fallback = not entire and failed and name == "stdout"
    row = {"source": name, "startByte": offset, "lines": 0}
    parts, group, start, used = [], None, 1, 0
    with path.open("rb") as f, tempfile.SpooledTemporaryFile(max_size=INLINE) as copy:
        f.seek(skip)
        for number, raw in enumerate(f, 1):
            row["lines"] = number
            line = raw.decode("utf-8", "replace")
            if not frozen:
                line = clean(line)
                copy.write(line.encode("utf-8"))
            if used > budget:
                continue
            if group is not None and not entire and HEADER.search(line):
                parts.append({"line": start, "text": "".join(group)})
                group = None
            if group is None:
                if not entire and not ERROR.search(line):
                    continue
                group, start = [], number
                used += 20
            used += len(line)
            group.append(line)
        if group is not None:
            parts.append({"line": start, "text": "".join(group)})
        size = f.tell() - skip if frozen else copy.tell()
        if fallback and not parts and size:
            used = size
            if size <= budget:
                original = f if frozen else copy
                original.seek(skip if frozen else 0)
                parts = [{"line": 1, "text": original.read().decode("utf-8", "replace")}]
        if parts and used <= budget:
            if len(parts) > 1:
                parts = collapse(parts)
            used = len(canonical(parts))
        if used > budget:
            row.update(file=str(path if frozen else spill(copy)), bytes=size, inline=False)
            row["firstLine"] = parts[0]["line"] if parts else 1
            return row, budget
        row["blocks"] = parts
        return row, budget - used


def report(root, box=None, *, full=False, select=None, failed=False):
    issues, rows = [], []
    saved = box / "result.json" if box else None
    frozen = bool(saved and saved.is_file())
    if frozen:
        data = read_json(saved)
        sources = [(k, box / v["path"], 0, v["offset"], v.get("mayIncludeEarlier", False))
                   for k, v in data["sources"].items()]
        issues.extend(data["issues"])
    elif box:
        sources = [(k, p, off, off, uncertain) for k, p, off, uncertain in live(root, box)]
    else:
        sources = [(k, p, 0, 0, False) for k, p in candidates(root)]
        # Unmanaged reports do not imply that different logs came from the same run.
        if not select:
            latest = {}
            for k, p, _, _, _ in sources:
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
    for name, path, skip, offset, uncertain in sources:
        if select and name != select:
            continue
        try:
            row, budget = evidence(name, path, skip, offset, budget, full=full, failed=failed, frozen=frozen)
            if uncertain:
                row["mayIncludeEarlier"] = True
            rows.append(row)
        except OSError as exc:
            issues.append({"source": name, "code": "read_failed", "errno": exc.errno})
    return {"scope": "run" if box else "local-files", "mode": "full" if full else "errors",
            "sources": rows, "issues": issues, "complete": not issues and bool(rows)}
