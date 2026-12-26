"""Small JSON protocol shared by the command line, resolver and installer."""

from __future__ import annotations

import contextlib
import hashlib
import json
import os
import re
import tempfile
from pathlib import Path

SCHEMA = "mcget/1"
LOADERS = ("fabric", "forge", "neoforge", "quilt")
MAX_MANIFEST = 16 * 1024 * 1024
MAX_JAR = 512 * 1024 * 1024
MAX_BATCH = 2 * 1024 * 1024 * 1024


class Problem(Exception):
    def __init__(self, code, **fields):
        super().__init__(code)
        self.detail = {"code": code, **fields}


def require(condition, code, **details):
    if not condition:
        raise Problem(code, **details)
    return condition


def canonical(value):
    return json.dumps(
        value, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False
    ).encode()


def fingerprint(value):
    return hashlib.sha256(canonical(value)).hexdigest()


def read_json(path, limit=MAX_MANIFEST):
    require(path.stat().st_size <= limit, "metadata_too_large", file=str(path))
    try:
        return json.loads(path.read_bytes())
    except (UnicodeError, ValueError, RecursionError):
        raise Problem("invalid_json", file=str(path)) from None


def cache_root():
    base = (
        os.environ.get("MCTOOLS_CACHE")
        or Path(os.environ.get("XDG_CACHE_HOME") or Path.home() / ".cache") / "mc-tools"
    )
    return Path(base).expanduser().resolve()


def atomic(path, content):
    path.parent.mkdir(mode=0o700, exist_ok=True, parents=True)
    fd, name = tempfile.mkstemp(dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as out:
            out.write(content)
        os.replace(name, path)
    finally:
        Path(name).unlink(missing_ok=True)


def file_hash(path, algorithm="sha512"):
    with path.open("rb") as src:
        return hashlib.file_digest(src, algorithm).hexdigest()


KINDS = {"mods": ".jar", "resourcepacks": ".zip", "shaderpacks": ".zip"}


def jar_name(name, folder="mods"):
    require(
        folder in KINDS
        and isinstance(name, str)
        and name.casefold().endswith(KINDS[folder])
        and len(name.encode()) <= 240
        and not name.startswith((".", "-", " "))
        and not re.search(r'[\x00-\x1f\x7f:/\\?*"<|>]', name)
        and not re.fullmatch(r"(?i)(?:aux|com\d|lpt\d|prn|con|nul)(?:\..*)?", name),
        "unsafe_filename",
        file=name,
    )
    return name


def label_id(value):
    return (
        require(
            isinstance(value, str)
            and re.fullmatch(r"[A-Za-z0-9_+.-]{1,128}", value)
            and value not in (".", ".."),
            "invalid_identifier",
            value=value,
        )
        and value
    )


@contextlib.contextmanager
def lock(root):
    path = cache_root() / "locks" / fingerprint(str(root))
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    with path.open("a+b") as stream:
        try:
            if os.name == "nt":
                import msvcrt

                stream.seek(0)
                msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl

                fcntl.flock(stream.fileno(), fcntl.LOCK_NB | fcntl.LOCK_EX)
        except OSError:
            raise Problem("instance_busy") from None
        yield
